"""Local fail-closed review of the default, unconfigured release. Never prints matching lines."""
import fnmatch, json, re, sys
from source_preflight import check as source_check
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
app = root / 'androidApp'
def need(condition, label):
    if not condition:
        sys.exit('Review required: ' + label)

source_check()
manifest = ET.parse(app / 'build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml')
a = '{http://schemas.android.com/apk/res/android}'
package = 'org.jeelunbound.photofriends'
need(manifest.getroot().get('package') == package, 'identity')
need(manifest.find('uses-sdk').get(a+'minSdkVersion') == '29', 'minimum SDK')
application = manifest.find('application')
for attr in ('allowBackup', 'usesCleartextTraffic'):
    need(application.get(a+attr) == 'false', attr)
for p in manifest.findall('uses-permission'):
    need(p.get(a+'name') in {'android.permission.' + k for k in (
        'INTERNET', 'ACCESS_NETWORK_STATE', 'READ_EXTERNAL_STORAGE', 'READ_MEDIA_IMAGES',
        'READ_MEDIA_VISUAL_USER_SELECTED')} | {'com.google.android.providers.gsf.permission.READ_GSERVICES',
        package+'.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'}, 'new permission')
for element in application:
    name = element.get(a+'name', '')
    if name.startswith(package + '.') and element.get(a+'exported') == 'true':
        need(name in (package+'.MainActivity', package+'.WalletSignatureCallbackActivity'), 'export')
    if name.endswith('.NativeShareSnapshotProvider'):
        need(element.get(a+'exported') == 'false' and element.get(a+'grantUriPermissions') == 'false'
             and [i.get(a+'pathPrefix') for i in element.findall('grant-uri-permission')] == ['/snapshot/'], 'snapshot')
flags = (app/'build/generated/source/buildConfig/release/org/jeelunbound/photofriends/BuildConfig.java').read_text()
need('_EMULATOR' not in flags, 'test flags in release')
for key in ('LIVE_AUTH_ENABLED','PHONE_AUTH_ENABLED','CONNECTED_METADATA_ENABLED','CONNECTED_DELETION_ENABLED'):
    need('PHOTO_MITRA_'+key+' = false;' in flags, 'release '+key)
gate = app/'src/release/java/org/jeelunbound/photofriends/auth/ConnectedTransferGate.kt'
need('fun allows(context: Context): Boolean = false' in gate.read_text(), 'transfer gate')
for directory in ('core/src/main','androidApp/src/main','androidApp/src/release','local-friend-network','hosting','scripts','tools/device-attestation/src/main'):
    for path in (root/directory).rglob('*'):
        if 'node_modules' in path.parts or path.is_symlink() or path.suffix not in ('.kt','.java','.js','.mjs','.xml','.sh','.py'):
            continue
        code = path.read_text()
        need(not re.search(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|AIza[\w-]{35}|gh[pousr]_[\w]{36}', code), 'sensitive pattern in '+path.name)
        if directory.startswith('androidApp'):
            need(not re.search(r'10\.0\.2\.2|demo-photo-mitra-auth|fictional_faces\.png',code), 'fixture constant in '+path.name)
ignores = json.loads((root/'firebase.cloud.json').read_text())['functions']['ignore']
for name in ['.env.local','.secret.local','hosted.js','journey.test.js','run-maintenance.js','qa-service-account.json']:
    need(any(fnmatch.fnmatchcase(name,pattern) for pattern in ignores), 'cloud archive exclusion')
for file in [root/'README.md' ,root/'docs/FINAL_PROJECT_HANDOVER.md',root/'docs/FINAL_COMPLETION_TRACKER.md']:
    for url in re.findall(r'\]\(([^)# ]+)',file.read_text()):
        if ':' not in url:
            need((file.parent/url).is_file(), 'local link in '+file.name)
print('Default release manifest, flags, model hashes, selected source patterns and local links OK')
