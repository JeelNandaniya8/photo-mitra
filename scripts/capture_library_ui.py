"""Legacy entry for the current guarded native screenshot workflow."""
from pathlib import Path
import runpy
runpy.run_path(str(Path(__file__).with_name('capture_native_ui.py')), run_name='__main__')
