"""Capture detector-only UI using fictional test portraits on the isolated AVD."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import struct

PROJECT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', default='emulator-5580')
parser.add_argument('--reference', action='store_true', help='Capture the local reference Save/Delete flow instead of detector UI.')
args = parser.parse_args()
if not re.fullmatch(r'emulator-\d+', args.serial):
    parser.error('Use the isolated test emulator.')
adb = [str(Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb'), '-s', args.serial]
package = 'org.jeelunbound.photofriends'

def run(*arguments, timeout=30):
    return subprocess.check_output(adb + list(arguments), timeout=timeout)

assert b'PhotoFriends_UI' in run('emu', 'avd', 'name'), 'Wrong emulator'
for apk in ['androidApp/build/outputs/apk/debug/androidApp-debug.apk',
            'androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk']:
    path = PROJECT / apk
    assert path.is_file(), 'Build app and instrumentation APKs first.'
    run('install', '-r', str(path))
try:
    for name, font, night, rotation in [
        ('face-check-light', '1.0', 'no', '0'),
        ('face-check-dark', '1.0', 'yes', '0'),
        ('face-check-large-text-landscape', '2.0', 'no', '1'),
    ]:
        run('shell', 'wm', 'size', 'reset')
        run('shell', 'wm', 'density', 'reset')
        run('shell', 'settings', 'put', 'system', 'font_scale', font)
        run('shell', 'cmd', 'uimode', 'night', night)
        run('shell', 'wm', 'user-rotation', 'lock', rotation)
        method = '.LocalFaceReferenceTest#oneFaceRequiresSeparateSaveAndCanBeDeleted' if args.reference else '.FaceViewerTest#explicitFaceCheckDetectsSyntheticFacesInTheActualViewer'
        rotation_argument = 'referenceCaptureRotation' if args.reference else 'faceCaptureRotation'
        result = run('shell', 'am', 'instrument', '-w', '-e', 'class',
            package + method,
            '-e', rotation_argument, 'landscape' if rotation == '1' else 'portrait',
            package + '.test/androidx.test.runner.AndroidJUnitRunner', timeout=90)
        if not re.search(rb'OK \(1 test\)', result):
            raise AssertionError(result.decode(errors='replace')[-2000:])
        filename = 'local-face-reference-saved.png' if args.reference else 'face-viewer.png'
        png = run('exec-out', 'run-as', package, 'cat', 'cache/' + filename)
        if args.reference: name = name.replace('face-check', 'local-reference')
        assert png.startswith(b'\x89PNG\r\n\x1a\n'), 'Missing real screenshot'
        width, height = struct.unpack('>II', png[16:24])
        assert (width > height) == (rotation == '1'), 'Unexpected capture orientation'
        (PROJECT / 'docs/screenshots' / (name + '.png')).write_bytes(png)
        print('Captured ' + name, flush=True)
finally:
    run('shell', 'wm', 'size', 'reset')
    run('shell', 'wm', 'density', 'reset')
    run('shell', 'settings', 'put', 'system', 'font_scale', '1.0')
    run('shell', 'cmd', 'uimode', 'night', 'no')
    run('shell', 'wm', 'user-rotation', 'lock', '0')
    run('shell', 'pm', 'revoke', package, 'android.permission.READ_MEDIA_IMAGES')
    run('shell', 'am', 'start', '-W', '-n', package + '/.MainActivity', '--ez', 'show_sample', 'true')
