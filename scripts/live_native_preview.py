"""Local, read-only live view of the actual Photo Mitra Android emulator."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
import argparse, re
import json, os, subprocess, threading, time

PROJECT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial',default='emulator-5580')
parser.add_argument('--port',type=int,default=8765)
mode=parser.add_mutually_exclusive_group()
mode.add_argument('--watch',action='store_true',help='Build/install source changes while the browser preview is visible.')
mode.add_argument('--refresh',action='store_true',help='Install and launch the existing internal APK, then exit.')
parser.add_argument('--sample-preview',action='store_true',help='Keep the explicit bundled-photo sample visible after builds.')
args=parser.parse_args()
if not re.fullmatch(r'emulator-\d+',args.serial) or not 1024<=args.port<=65535:parser.error('Use a test emulator and an unprivileged port.')
sdk=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or str(PROJECT/'.tooling/preview-sdk')
ADB=str(Path(sdk)/'platform-tools/adb')
if not Path(ADB).is_file():parser.error('Set ANDROID_HOME to the Android SDK path.')
DEVICE=args.serial
PORT=args.port
PAUSE=PROJECT/'.preview-build-paused'
APK=PROJECT/'androidApp/build/outputs/apk/debug/androidApp-debug.apk'
PACKAGE='org.jeelunbound.photofriends'
ORIGIN='http://127.0.0.1:'+str(PORT)
VIEWER_TIMEOUT=6
BUILD_DEBOUNCE=2
lock=threading.Lock()
frame=b''
last_frame_request=float('-inf')
state={'build':'Current internal build','live':False}
PAGE='''<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Photo Mitra · Live Android</title><style>*{box-sizing:border-box}html,body{margin:0;width:100%;height:100%;background:#10131c;color:#f1f5ed;font:15px system-ui}main{height:100dvh;display:grid;grid-template-rows:auto 1fr}header{padding:12px 20px;display:flex;align-items:center;gap:14px;background:#1b2130}b{font-weight:550}small{color:#b6c6bb}button{margin-left:auto;background:#abbaff;color:#172036;border:0;border-radius:10px;padding:12px 18px;font:inherit;cursor:pointer;min-height:44px}section{min-height:0;display:grid;place-items:center;padding:12px}img{max-width:100%;max-height:calc(100dvh - 88px);object-fit:contain;border-radius:12px}body:fullscreen header,body.presentation header{display:none}body:fullscreen img,body.presentation img{max-height:100dvh;border-radius:0}body:fullscreen section,body.presentation section{padding:0}p{position:fixed;bottom:4px;margin:0;color:#b6c6bb;font-size:11px;pointer-events:none}</style><main><header><b>Photo Mitra · Read-only</b><small id="status">Connecting to native Android…</small><button id="full">Full screen</button></header><section><img id="screen" alt="Live screen from the actual Android app"></section></main><script>const img=document.getElementById('screen'),status=document.getElementById('status');let previous;document.getElementById('full').onclick=()=>{document.body.classList.add('presentation');document.body.requestFullscreen?.().catch(()=>{})};document.addEventListener('keydown',e=>{if(e.key==='Escape')document.body.classList.remove('presentation')});async function update(){if(document.hidden){setTimeout(update,1000);return}try{const response=await fetch('/frame.png',{cache:'no-store'});if(response.ok){const blob=await response.blob();const url=URL.createObjectURL(blob);img.onload=()=>{if(previous)URL.revokeObjectURL(previous);previous=url};img.src=url}const s=await fetch('/status',{cache:'no-store'}).then(r=>r.json());status.textContent=(s.live?'Live Android · ':'Reconnecting · ')+s.build}catch(e){status.textContent='Connection interrupted; last frame shown'}setTimeout(update,1000)}update()</script></html>'''.encode()

def adb(*args):
    return subprocess.check_output([ADB,'-s',DEVICE,*args],timeout=20,stderr=subprocess.DEVNULL)

def preview_device():
    try:
        return adb('emu','avd','name').splitlines()[:1]==[b'PhotoFriends_UI']
    except (OSError,subprocess.SubprocessError):
        return False

def require_preview_device():
    if not preview_device():
        raise RuntimeError(f'Start PhotoFriends_UI on {DEVICE} before using the preview.')

def refresh():
    require_preview_device()
    if not APK.is_file():
        raise RuntimeError('Internal debug APK is missing. Run :androidApp:assembleDebug once.')
    adb('install','-r',str(APK))
    adb('shell','am','force-stop',PACKAGE)
    result=adb('shell','am','start','-W','-n',PACKAGE+'/.MainActivity',
        *(['--ez','show_sample','true'] if args.sample_preview else []))
    if b'Status: ok' not in result:
        raise RuntimeError('Android did not confirm that Photo Mitra started.')

def viewer_active():
    # Call with lock held. Only frame requests renew the viewer's heartbeat.
    return time.monotonic()-last_frame_request < VIEWER_TIMEOUT

def capture():
    global frame
    while True:
        with lock:
            active=viewer_active()
            if not active:
                frame=b''
                state['live']=False
        if not active:
            time.sleep(0.8)
            continue
        data=b''
        try:
            if preview_device():
                data=adb('exec-out','screencap','-p')
        except (OSError,subprocess.SubprocessError):
            pass
        with lock:
            frame=data if data.startswith(b'\x89PNG') and len(data)<=8*1024*1024 else b''
            state['live']=bool(frame)
        time.sleep(0.8)

def signature():
    files=[]
    for base in [PROJECT/'core/src/main',PROJECT/'androidApp/src/main']:
        for file in base.rglob('*'):
            if file.is_file() and file.resolve().is_relative_to(PROJECT):
                try:s=file.stat();files.append((str(file),s.st_mtime_ns,s.st_size))
                except FileNotFoundError:continue
    for file in [PROJECT/'build.gradle.kts',PROJECT/'settings.gradle.kts',PROJECT/'gradle.properties',PROJECT/'core/build.gradle.kts',PROJECT/'androidApp/build.gradle.kts']:
        s=file.stat();files.append((str(file),s.st_mtime_ns,s.st_size))
    return sorted(files)

def watch():
    attempted=None
    candidate=None
    first_seen=0.0
    while True:
        time.sleep(1)
        if PAUSE.exists():
            candidate=None
            with lock:state['build']='Build watcher paused for verification'
            continue
        with lock:
            if not viewer_active() or not state['live']:
                candidate=None
                continue
            if state['build']=='Build watcher paused for verification':
                state['build']='Current internal build'
        current=signature()
        if attempted is None and APK.is_file():
            if max((entry[1] for entry in current),default=0)<=APK.stat().st_mtime_ns:
                attempted=current
        if current==attempted:
            candidate=None
            continue
        if current!=candidate:
            candidate=current
            first_seen=time.monotonic()
            continue
        if time.monotonic()-first_seen<BUILD_DEBOUNCE:
            continue
        if PAUSE.exists() or not preview_device():
            continue
        with lock:
            if not viewer_active():
                candidate=None
                continue
            state['build']='Building changes…'
        attempted=current
        env=os.environ.copy()
        env['ANDROID_HOME']=sdk
        try:
            log_path=PROJECT/'.tooling/live-build.log'
            log_path.parent.mkdir(exist_ok=True)
            with log_path.open('wb') as log:
                subprocess.run([os.environ.get('PHOTO_MITRA_GRADLE',str(PROJECT/'gradlew')),':androidApp:assembleDebug','--console=plain'],cwd=PROJECT,env=env,stdout=log,stderr=subprocess.STDOUT,check=True,timeout=180)
            refresh()
            with lock:state['build']='Updated native build'
            print('New Android build installed and shown.',flush=True)
        except (OSError,RuntimeError,subprocess.SubprocessError):
            with lock:state['build']='Preview update failed. Check the terminal.'
            print(f'Preview update failed. Build log: {log_path}. Use --refresh to retry install.',flush=True)

class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def do_GET(self):
        global last_frame_request
        if self.headers.get('Host') not in ('127.0.0.1:'+str(PORT),'localhost:'+str(PORT)):
            self.send_error(403);return
        if self.headers.get('Origin') not in (None,ORIGIN,'http://localhost:'+str(PORT)) or self.headers.get('Sec-Fetch-Site')=='cross-site':
            self.send_error(403);return
        path=urlsplit(self.path).path
        with lock:
            if path=='/frame.png':last_frame_request=time.monotonic()
            if path=='/':data=PAGE;kind='text/html; charset=utf-8'
            elif path=='/frame.png' and frame:data=frame;kind='image/png'
            elif path=='/status':data=json.dumps(state).encode();kind='application/json'
            elif path=='/frame.png':self.send_error(503);return
            else:self.send_error(404);return
        self.send_response(200)
        self.send_header('Content-Type',kind)
        self.send_header('Content-Length',str(len(data)))
        self.send_header('Cache-Control','no-store')
        self.send_header('X-Content-Type-Options','nosniff')
        self.send_header('Cross-Origin-Resource-Policy','same-origin')
        self.end_headers();self.wfile.write(data)

try:
    require_preview_device()
    if args.refresh:
        refresh()
        print('Existing internal APK installed and opened.',flush=True)
        raise SystemExit(0)
except (OSError,RuntimeError,subprocess.SubprocessError) as error:
    parser.exit(1,f'{error}\n')
server=ThreadingHTTPServer(('127.0.0.1',PORT),Handler)
threading.Thread(target=capture,daemon=True).start()
if args.watch:threading.Thread(target=watch,daemon=True).start()
print('Read-only native preview listening on '+ORIGIN,flush=True)
server.serve_forever()
