"""Capture the photo-first design on the isolated, disposable PhotoFriends_UI AVD."""
import argparse, os, re, struct, subprocess
from pathlib import Path
import xml.etree.ElementTree as ET
PROJECT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial',default='emulator-5580')
args=parser.parse_args()
if not re.fullmatch(r'emulator-\d+',args.serial):parser.error('Use the isolated test emulator.')
ADB=[str(Path(os.environ['ANDROID_HOME'])/'platform-tools/adb'),'-s',args.serial]
PACKAGE='org.jeelunbound.photofriends'
OUT=PROJECT/'docs/screenshots'
def run(*args):return subprocess.check_output(ADB+list(args),timeout=30)
assert b'PhotoFriends_UI' in run('emu','avd','name'),'Wrong emulator'
def tree():
 run('shell','uiautomator','dump','/sdcard/photo-mitra-ui.xml')
 return run('exec-out','cat','/sdcard/photo-mitra-ui.xml')
def launch(sample=True):
 run('shell','am','force-stop',PACKAGE)
 run('shell','am','start','-W','-n',PACKAGE+'/.MainActivity','--ez','show_sample',str(sample).lower())
def capture(name,expected,landscape=False):
 for _ in range(5):
  xml=tree();png=run('exec-out','screencap','-p')
  width,height=struct.unpack('>II',png[16:24])
  if expected in xml.decode() and (width>height)==landscape:break
 else:raise AssertionError('Missing state '+name)
 (OUT/(name+'.xml')).write_bytes(xml);(OUT/(name+'.png')).write_bytes(png)
 print('Captured '+name,flush=True)
def tap(attribute,value):
 for node in ET.fromstring(tree()).iter('node'):
  if node.get(attribute)==value:
   l,t,r,b=map(int,re.findall(r'\d+',node.get('bounds')))
   run('shell','input','tap',str((l+r)//2),str((t+b)//2));return
 raise AssertionError('Missing action '+value)
run('install','-r',str(PROJECT/'androidApp/build/outputs/apk/debug/androidApp-debug.apk'))
# This AVD contains synthetic test data only. No production account exists here.
run('shell','pm','clear',PACKAGE)
run('shell','wm','user-rotation','lock','0')
try:
 for name,size,density,font,night in [
  ('redesign-sample-light','reset','reset','1.0','no'),
  ('redesign-sample-dark','reset','reset','1.0','yes'),
  ('redesign-sample-large-text','720x1600','360','2.0','no')]:
  run('shell','wm','size',size);run('shell','wm','density',density)
  run('shell','settings','put','system','font_scale',font);run('shell','cmd','uimode','night',night)
  launch();capture(name,'Sample preview')
 run('shell','wm','size','reset');run('shell','wm','density','reset')
 run('shell','settings','put','system','font_scale','1.0')
 run('shell','wm','user-rotation','lock','1')
 launch();capture('redesign-sample-landscape','Sample preview',True)
 run('shell','wm','user-rotation','lock','0')
 launch();tap('content-desc','Photo 1. Open full preview.');capture('redesign-preview','Photo preview')
 launch(False);capture('redesign-access','Choose photos')
 tap('resource-id',PACKAGE+':id/people_tab');capture('redesign-people','Connect a friend')
finally:
 run('shell','wm','size','reset');run('shell','wm','density','reset')
 run('shell','settings','put','system','font_scale','1.0')
 run('shell','wm','user-rotation','lock','0');run('shell','settings','put','system','accelerometer_rotation','1')
 run('shell','cmd','uimode','night','no');launch()
 print('Emulator defaults restored; sample preview shown.',flush=True)
