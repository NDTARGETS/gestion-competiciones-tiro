"""API para las tablets de puntuación.

Todas las llamadas llevan las cabeceras:
  X-Clave:         clave de emparejamiento (la del QR del PC)
  X-Tablet:        identificador único de la tablet (UUID generado en la tablet)
  X-Tablet-Nombre: nombre visible de la tablet ("Tablet 1")

Una competición solo la puede puntuar una tablet a la vez: la tablet la
"toma" y el PC puede liberarla. Los disparos se envían como operaciones
con un op_id único; reenviar una operación ya recibida no la repite.
"""
from fastapi import APIRouter, Depends, Header, HTTPException, Request
from pydantic import BaseModel

from . import reglas, servicio

VERSION_API = 1


class Tablet(BaseModel):
    id: str
    nombre: str


class Operacion(BaseModel):
    op_id: str
    inscripcion_id: int
    numero: int
    decimas: int | None  # None = borrar el disparo
    interior: bool = False


class Envio(BaseModel):
    ops: list[Operacion]


def crear_router(con) -> APIRouter:
    r = APIRouter(prefix="/api")

    def tablet(x_clave: str = Header(""), x_tablet: str = Header(""),
               x_tablet_nombre: str = Header("Tablet")) -> Tablet:
        clave = con.execute("SELECT valor FROM config WHERE clave = 'clave_tablets'").fetchone()[0]
        if x_clave != clave:
            raise HTTPException(401, "Clave incorrecta: vuelve a escanear el QR del PC")
        if not x_tablet:
            raise HTTPException(400, "Falta el identificador de la tablet")
        con.execute(
            "INSERT INTO tablet (id, nombre, ultima_conexion) VALUES (?, ?, strftime('%Y-%m-%dT%H:%M:%S', 'now', 'localtime')) "
            "ON CONFLICT (id) DO UPDATE SET nombre = excluded.nombre, ultima_conexion = excluded.ultima_conexion",
            (x_tablet, x_tablet_nombre[:40]))
        con.commit()
        return Tablet(id=x_tablet, nombre=x_tablet_nombre[:40])

    def competicion_de_tablet(cid: int, t: Tablet):
        c = con.execute("SELECT c.*, t.nombre AS tablet_nombre FROM competicion c "
                        "LEFT JOIN tablet t ON t.id = c.tablet_id WHERE c.id = ?", (cid,)).fetchone()
        if not c:
            raise HTTPException(404, "Competición no encontrada")
        if c["tablet_id"] != t.id:
            raise HTTPException(409, f"La competición la está puntuando {c['tablet_nombre'] or 'otra tablet'}"
                                if c["tablet_id"] else "Primero hay que tomar la competición")
        return c

    @r.get("/hola")
    def hola(t: Tablet = Depends(tablet)):
        return {"servidor": "competiciones-tiro", "version_api": VERSION_API, "tablet": t.nombre}

    @r.get("/club")
    def club(t: Tablet = Depends(tablet)):
        """Nombre y logo del club (el logo solo en formatos que la tablet sabe pintar)."""
        cfg = dict(con.execute("SELECT clave, valor FROM config").fetchall())
        tipo = cfg.get("club_logo_tipo", "")
        logo = cfg.get("club_logo") if tipo in ("image/png", "image/jpeg", "image/webp") else None
        return {"nombre": cfg.get("club_nombre", ""), "logo": logo}

    @r.get("/competiciones")
    def competiciones(t: Tablet = Depends(tablet)):
        filas = con.execute(
            "SELECT c.id, c.nombre, c.fecha_inicio, c.lugar, c.tablet_id, t.nombre AS tablet_nombre, "
            "(SELECT COUNT(*) FROM entrada e WHERE e.competicion_id = c.id AND e.estado != 'cerrada') AS abiertas "
            "FROM competicion c LEFT JOIN tablet t ON t.id = c.tablet_id "
            "ORDER BY c.fecha_inicio DESC").fetchall()
        return [{"id": f["id"], "nombre": f["nombre"], "fecha": f["fecha_inicio"], "lugar": f["lugar"],
                 "entradas_abiertas": f["abiertas"], "mia": f["tablet_id"] == t.id,
                 "ocupada_por": f["tablet_nombre"] if f["tablet_id"] and f["tablet_id"] != t.id else None}
                for f in filas if f["abiertas"] > 0]

    @r.post("/competiciones/{cid}/tomar")
    def tomar(cid: int, t: Tablet = Depends(tablet)):
        cur = con.execute("UPDATE competicion SET tablet_id = ? WHERE id = ? AND "
                          "(tablet_id IS NULL OR tablet_id = ?)", (t.id, cid, t.id))
        con.commit()
        if cur.rowcount == 0:
            competicion_de_tablet(cid, t)  # lanza el error adecuado
        return {"ok": True}

    @r.post("/competiciones/{cid}/soltar")
    def soltar(cid: int, t: Tablet = Depends(tablet)):
        con.execute("UPDATE competicion SET tablet_id = NULL WHERE id = ? AND tablet_id = ?", (cid, t.id))
        con.commit()
        return {"ok": True}

    @r.get("/competiciones/{cid}/paquete")
    def paquete(cid: int, t: Tablet = Depends(tablet)):
        """Todo lo que la tablet necesita para puntuar sin conexión."""
        c = competicion_de_tablet(cid, t)
        modalidades = {}
        for m in con.execute("SELECT m.* FROM modalidad m JOIN competicion_modalidad cm "
                             "ON cm.modalidad_id = m.id WHERE cm.competicion_id = ?", (cid,)):
            modalidades[m["id"]] = {
                "id": m["id"], "codigo": m["codigo"], "nombre": m["nombre"],
                "disparos": m["disparos"], "disparos_por_serie": m["disparos_por_serie"],
                "decimales": bool(m["decimales"]), "max_decimas": m["max_disparo"],
                "interiores": m["interiores"], "nombre_interior": reglas.NOMBRE_INTERIOR[m["interiores"]]}
        entradas = []
        for e in con.execute("SELECT * FROM entrada WHERE competicion_id = ? ORDER BY numero", (cid,)).fetchall():
            puestos = []
            for p in con.execute(
                    "SELECT a.puesto, i.id AS inscripcion_id, i.modalidad_id, i.categoria, i.dorsal, "
                    "d.nombre, d.apellidos FROM asignacion a JOIN inscripcion i ON i.id = a.inscripcion_id "
                    "JOIN deportista d ON d.id = i.deportista_id WHERE a.entrada_id = ? ORDER BY a.puesto",
                    (e["id"],)).fetchall():
                dsp = servicio.disparos(con, p["inscripcion_id"])
                puestos.append({
                    "puesto": p["puesto"], "inscripcion_id": p["inscripcion_id"],
                    "modalidad_id": p["modalidad_id"], "categoria": p["categoria"], "dorsal": p["dorsal"],
                    "deportista": f"{p['apellidos']}, {p['nombre']}",
                    "disparos": [{"numero": n, "decimas": v[0], "interior": bool(v[1])}
                                 for n, v in sorted(dsp.items())]})
            entradas.append({"id": e["id"], "numero": e["numero"], "hora_inicio": e["hora_inicio"],
                             "estado": e["estado"], "puestos": puestos})
        return {"competicion": {"id": c["id"], "nombre": c["nombre"], "fecha": c["fecha_inicio"]},
                "modalidades": list(modalidades.values()), "entradas": entradas}

    @r.post("/disparos")
    def disparos(envio: Envio, t: Tablet = Depends(tablet)):
        """Recibe la cola de la tablet. Cada operación se responde por separado.

        aceptada: guardada (o ya se había recibido antes).
        rechazada: no se puede guardar nunca (entrada cerrada, valor imposible,
                   la competición la tiene otra tablet...). La tablet la muestra
                   y la saca de la cola.
        """
        resultados = []
        for op in envio.ops:
            if con.execute("SELECT 1 FROM sync_op WHERE op_id = ?", (op.op_id,)).fetchone():
                resultados.append({"op_id": op.op_id, "estado": "aceptada"})
                continue
            fila = con.execute("SELECT competicion_id FROM inscripcion WHERE id = ?",
                               (op.inscripcion_id,)).fetchone()
            try:
                if not fila:
                    raise servicio.Error("La inscripción ya no existe en el PC")
                try:
                    competicion_de_tablet(fila[0], t)
                except HTTPException as e:
                    raise servicio.Error(e.detail)
                servicio.guardar_disparo(con, op.inscripcion_id, op.numero, op.decimas,
                                         op.interior, dispositivo=t.nombre)
                con.execute("INSERT INTO sync_op (op_id, tablet_id) VALUES (?, ?)", (op.op_id, t.id))
                con.commit()
                resultados.append({"op_id": op.op_id, "estado": "aceptada"})
            except servicio.Error as e:
                con.rollback()
                resultados.append({"op_id": op.op_id, "estado": "rechazada", "motivo": str(e)})
        return {"resultados": resultados}

    return r
