"""NDT Match Manager. Arranca el programa en el PC del campo y abre el navegador.

Escucha en toda la red local (0.0.0.0) para que los móviles puedan
conectarse en la fase 2. Base de datos: variable TIRO_DB o
~/competiciones_tiro.sqlite3
"""
import os
import threading
import webbrowser

import uvicorn

from servidor.app import crear_app

PUERTO = int(os.environ.get("TIRO_PUERTO", "8765"))

if __name__ == "__main__":
    threading.Timer(1.5, lambda: webbrowser.open(f"http://localhost:{PUERTO}")).start()
    uvicorn.run(crear_app(), host="0.0.0.0", port=PUERTO)
