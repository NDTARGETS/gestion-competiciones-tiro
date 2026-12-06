"""Base de datos SQLite del programa de competiciones.

Las puntuaciones se guardan en décimas de punto (enteros) para evitar
errores de redondeo: 10.4 -> 104, un 9 en pistola -> 90.
"""
import os
import sqlite3
from pathlib import Path

ESQUEMA = """
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS modalidad (
    id INTEGER PRIMARY KEY,
    codigo TEXT UNIQUE NOT NULL,
    nombre TEXT NOT NULL,
    tipo TEXT NOT NULL CHECK (tipo IN ('aire', 'fuego')),
    arma TEXT NOT NULL CHECK (arma IN ('corta', 'larga')),
    distancia_m INTEGER NOT NULL,
    disparos INTEGER NOT NULL CHECK (disparos > 0),
    disparos_por_serie INTEGER NOT NULL CHECK (disparos_por_serie > 0),
    decimales INTEGER NOT NULL DEFAULT 0,
    -- 'ninguno', 'diez' (dieces interiores), 'x', 'v'
    interiores TEXT NOT NULL DEFAULT 'diez',
    -- valor máximo de un disparo en décimas (109 = 10.9; 100 = 10; 50 = 5)
    max_disparo INTEGER NOT NULL DEFAULT 100,
    -- 'issf_enteros', 'issf_decimales', 'interiores'
    desempate TEXT NOT NULL DEFAULT 'issf_enteros',
    tiene_final INTEGER NOT NULL DEFAULT 0,
    notas TEXT NOT NULL DEFAULT '',
    activa INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE IF NOT EXISTS deportista (
    id INTEGER PRIMARY KEY,
    nombre TEXT NOT NULL,
    apellidos TEXT NOT NULL,
    dni TEXT NOT NULL DEFAULT '',
    licencia TEXT NOT NULL DEFAULT '',
    club TEXT NOT NULL DEFAULT '',
    fecha_nacimiento TEXT,
    sexo TEXT NOT NULL CHECK (sexo IN ('M', 'F')),
    email TEXT NOT NULL DEFAULT '',
    telefono TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS competicion (
    id INTEGER PRIMARY KEY,
    nombre TEXT NOT NULL,
    fecha_inicio TEXT NOT NULL,
    fecha_fin TEXT NOT NULL,
    lugar TEXT NOT NULL DEFAULT '',
    ambito TEXT NOT NULL DEFAULT 'social',
    notas TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS competicion_modalidad (
    competicion_id INTEGER NOT NULL REFERENCES competicion(id) ON DELETE CASCADE,
    modalidad_id INTEGER NOT NULL REFERENCES modalidad(id),
    PRIMARY KEY (competicion_id, modalidad_id)
);

CREATE TABLE IF NOT EXISTS inscripcion (
    id INTEGER PRIMARY KEY,
    competicion_id INTEGER NOT NULL REFERENCES competicion(id) ON DELETE CASCADE,
    modalidad_id INTEGER NOT NULL REFERENCES modalidad(id),
    deportista_id INTEGER NOT NULL REFERENCES deportista(id),
    categoria TEXT NOT NULL,
    dorsal TEXT NOT NULL DEFAULT '',
    pagado INTEGER NOT NULL DEFAULT 0,
    UNIQUE (competicion_id, modalidad_id, deportista_id)
);

CREATE TABLE IF NOT EXISTS entrada (
    id INTEGER PRIMARY KEY,
    competicion_id INTEGER NOT NULL REFERENCES competicion(id) ON DELETE CASCADE,
    numero INTEGER NOT NULL,
    hora_inicio TEXT NOT NULL DEFAULT '',
    estado TEXT NOT NULL DEFAULT 'preparada'
        CHECK (estado IN ('preparada', 'en_curso', 'cerrada')),
    UNIQUE (competicion_id, numero)
);

CREATE TABLE IF NOT EXISTS asignacion (
    id INTEGER PRIMARY KEY,
    entrada_id INTEGER NOT NULL REFERENCES entrada(id) ON DELETE CASCADE,
    puesto INTEGER NOT NULL CHECK (puesto > 0),
    inscripcion_id INTEGER NOT NULL UNIQUE REFERENCES inscripcion(id) ON DELETE CASCADE,
    UNIQUE (entrada_id, puesto)
);

-- Un disparo por (inscripción, número). El id es un UUID para que los
-- móviles puedan crearlo sin conexión y reenviarlo sin duplicar.
CREATE TABLE IF NOT EXISTS disparo (
    id TEXT PRIMARY KEY,
    inscripcion_id INTEGER NOT NULL REFERENCES inscripcion(id) ON DELETE CASCADE,
    numero INTEGER NOT NULL CHECK (numero > 0),
    decimas INTEGER NOT NULL CHECK (decimas >= 0),
    interior INTEGER NOT NULL DEFAULT 0,
    dispositivo TEXT NOT NULL DEFAULT 'pc',
    momento TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%f', 'now')),
    UNIQUE (inscripcion_id, numero)
);

-- Configuración general (clave para emparejar tablets, etc.)
CREATE TABLE IF NOT EXISTS config (
    clave TEXT PRIMARY KEY,
    valor TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tablet (
    id TEXT PRIMARY KEY,
    nombre TEXT NOT NULL,
    ultima_conexion TEXT
);

-- Operaciones ya recibidas de las tablets: reenviar la misma no duplica nada.
CREATE TABLE IF NOT EXISTS sync_op (
    op_id TEXT PRIMARY KEY,
    tablet_id TEXT NOT NULL,
    momento TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%f', 'now'))
);

-- Registro de correcciones, útil para reclamaciones.
CREATE TABLE IF NOT EXISTS disparo_historial (
    id INTEGER PRIMARY KEY,
    inscripcion_id INTEGER NOT NULL,
    numero INTEGER NOT NULL,
    decimas_antes INTEGER,
    interior_antes INTEGER,
    decimas_despues INTEGER,
    interior_despues INTEGER,
    dispositivo TEXT NOT NULL,
    momento TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%f', 'now'))
);
"""


def ruta_por_defecto() -> Path:
    return Path(os.environ.get("TIRO_DB", Path.home() / "competiciones_tiro.sqlite3"))


def conectar(ruta: str | Path | None = None) -> sqlite3.Connection:
    ruta = ruta or ruta_por_defecto()
    con = sqlite3.connect(ruta, check_same_thread=False)
    con.row_factory = sqlite3.Row
    con.execute("PRAGMA foreign_keys = ON")
    con.execute("PRAGMA journal_mode = WAL")
    return con


def _columnas(con, tabla):
    return {f["name"] for f in con.execute(f"PRAGMA table_info({tabla})")}


def inicializar(con: sqlite3.Connection) -> None:
    """Crea las tablas, aplica cambios de versión y precarga las modalidades."""
    import secrets

    from .modalidades import MODALIDADES

    con.executescript(ESQUEMA)
    # Una competición solo la puntúa una tablet a la vez.
    if "tablet_id" not in _columnas(con, "competicion"):
        con.execute("ALTER TABLE competicion ADD COLUMN tablet_id TEXT REFERENCES tablet(id)")
    con.execute("INSERT OR IGNORE INTO config VALUES ('clave_tablets', ?)",
                (secrets.token_urlsafe(9),))
    if con.execute("SELECT COUNT(*) FROM modalidad").fetchone()[0] == 0:
        columnas = list(MODALIDADES[0].keys())
        con.executemany(
            f"INSERT INTO modalidad ({', '.join(columnas)}) "
            f"VALUES ({', '.join('?' for _ in columnas)})",
            [tuple(m[c] for c in columnas) for m in MODALIDADES],
        )
    con.commit()
