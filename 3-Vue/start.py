import os,sys,threading,webbrowser,runpy
from pathlib import Path
if sys.version_info<(3,10):
    raise SystemExit('Python 3.10+ required')
root=Path(__file__).resolve().parent
if not (root/'dist'/'index.html').is_file():
    raise SystemExit('缺少大屏构建产物。请在项目目录运行 npm ci 和 npm run build。')
sys.path.insert(0,str(root/'backend'))
threading.Timer(1,lambda:webbrowser.open('http://127.0.0.1:8765/')).start()
runpy.run_path(str(root/'backend'/'server.py'),run_name='__main__')
