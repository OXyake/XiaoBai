"""Android framework doubles for the host javac harnesses.

The harnesses in this directory compile a slice of the real core sources and run
them on the desktop JVM, so `android.*` / `org.json.*` must be supplied. The
doubles already exist as strings in the two lifecycle test modules; keeping a
second copy here would drift, so this module materialises that one source of
truth into a directory and hands out a `-sourcepath` so `javac` can pull in only
the classes a given compile actually references.

Usage in a harness test:

    from hoststubs import SOURCEPATH
    subprocess.run(['javac', '-sourcepath', SOURCEPATH, ...])
"""
from pathlib import Path
import shutil
import sys
import tempfile

REPO = Path(__file__).resolve().parents[2]
for _p in (REPO / 'tests', REPO / 'offline-core' / 'tests'):
    if str(_p) not in sys.path:
        sys.path.insert(0, str(_p))

import test_player_lifecycle as _player          # noqa: E402
import test_production_lifecycle as _lifecycle   # noqa: E402


_PERMISSIVE_LOG = """
package android.util;
public final class Log {
 public static int v(String t,String m){return 0;}
 public static int d(String t,String m){return 0;}
 public static int i(String t,String m){return 0;}
 public static int w(String t,String m){return 0;}
 public static int e(String t,String m){return 0;}
 public static int e(String t,String m,Throwable x){return 0;}
 public static int w(String t,String m,Throwable x){return 0;}
 public static int d(String t,String m,Throwable x){return 0;}
 public static int i(String t,String m,Throwable x){return 0;}
 public static String getStackTraceString(Throwable x){return String.valueOf(x);}
}

"""

def _sources():
    merged = {}
    merged.update(_player.STUBS)
    merged.update(_lifecycle.STUBS)
    # Only framework/JSON doubles: a com.xiaobai.* double could shadow the real
    # class a harness compiles for real.
    picked = {rel: body for rel, body in merged.items()
              if rel.startswith('android/')}
    # The lifecycle harness uses a strict Log that throws on any diagnostic it
    # did not expect. Harnesses that merely need the API must not inherit that
    # trap, so the shared tree carries a permissive Log.
    picked['android/util/Log.java'] = _PERMISSIVE_LOG
    return picked


def _materialise():
    root = Path(tempfile.mkdtemp(prefix='hoststubs-'))
    for rel, body in _sources().items():
        path = root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(body, encoding='utf-8')
    return root


ROOT = _materialise()
SOURCEPATH = str(ROOT)
JAVAC = ['-sourcepath', SOURCEPATH]


def cleanup():
    shutil.rmtree(ROOT, ignore_errors=True)
