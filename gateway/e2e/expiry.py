"""Start a real test listener with a short preview capability lifetime."""

import sys
from pathlib import Path

import uvicorn

from opdgw.app import create_app
from opdgw.od import PreviewScopes

if __name__ == "__main__":
    root, port, url, ttl = sys.argv[1:]
    app = create_app(Path(root), od_url=url, paid_per_day=0)
    app.state.od.preview_scopes = PreviewScopes(ttl=float(ttl))
    uvicorn.run(app, host="127.0.0.1", port=int(port), access_log=False)
