"""Operaciones sobre la base de datos compartidas por la web del PC y la API."""
import sqlite3
import uuid
from datetime import date

from . import reglas


class Error(Exception):
    pass


def modalidad_de_inscripcion(con, inscripcion_id: int) -> sqlite3.Row:
    fila = con.execute(
        "SELECT m.* FROM inscripcion i JOIN modalidad m ON m.id = i.modalidad_id "
        "WHERE i.id = ?", (inscripcion_id,)).fetchone()
    if not fila:
        raise Error("Inscripción no encontrada")
    return fila


def estado_entrada_de_inscripcion(con, inscripcion_id: int) -> str | None:
    fila = con.execute(
        "SELECT e.estado FROM asignacion a JOIN entrada e ON e.id = a.entrada_id "
        "WHERE a.inscripcion_id = ?", (inscripcion_id,)).fetchone()
    return fila["estado"] if fila else None


def disparos(con, inscripcion_id: int) -> dict[int, tuple[int, int]]:
    return {f["numero"]: (f["decimas"], f["interior"]) for f in con.execute(
        "SELECT numero, decimas, interior FROM disparo WHERE inscripcion_id = ?",
        (inscripcion_id,))}


def guardar_disparo(con, inscripcion_id: int, numero: int, decimas: int | None,
                    interior: bool, dispositivo: str = "pc",
                    disparo_id: str | None = None) -> None:
    """Crea, corrige o borra (decimas=None) un disparo y deja rastro."""
    mod = modalidad_de_inscripcion(con, inscripcion_id)
    if not 1 <= numero <= mod["disparos"]:
        raise Error(f"Disparo {numero} fuera de rango (1 a {mod['disparos']})")
    if estado_entrada_de_inscripcion(con, inscripcion_id) == "cerrada":
        raise Error("La entrada está cerrada: no se pueden cambiar puntuaciones")
    if decimas is not None:
        if decimas < 0 or decimas > mod["max_disparo"]:
            raise Error(f"Disparo {numero}: valor fuera de rango")
        if not mod["decimales"] and decimas % 10:
            raise Error(f"Disparo {numero}: esta modalidad se puntúa sin decimales")
        if mod["decimales"] and 0 < decimas < 10:
            raise Error(f"Disparo {numero}: con decimales el mínimo es 1.0 (o 0)")
        if interior and not reglas.interior_permitido(decimas, mod["interiores"], mod["max_disparo"]):
            raise Error(f"Disparo {numero}: solo un disparo del valor máximo puede ser interior")
    previo = con.execute(
        "SELECT decimas, interior FROM disparo WHERE inscripcion_id = ? AND numero = ?",
        (inscripcion_id, numero)).fetchone()
    antes = (previo["decimas"], previo["interior"]) if previo else (None, None)
    despues = (decimas, int(bool(interior))) if decimas is not None else (None, None)
    if antes == despues:
        return
    if decimas is None:
        con.execute("DELETE FROM disparo WHERE inscripcion_id = ? AND numero = ?",
                    (inscripcion_id, numero))
    elif previo:
        con.execute(
            "UPDATE disparo SET decimas = ?, interior = ?, dispositivo = ?, "
            "momento = strftime('%Y-%m-%dT%H:%M:%f', 'now') "
            "WHERE inscripcion_id = ? AND numero = ?",
            (decimas, despues[1], dispositivo, inscripcion_id, numero))
    else:
        con.execute(
            "INSERT INTO disparo (id, inscripcion_id, numero, decimas, interior, dispositivo) "
            "VALUES (?, ?, ?, ?, ?, ?)",
            (disparo_id or str(uuid.uuid4()), inscripcion_id, numero, decimas,
             despues[1], dispositivo))
    con.execute(
        "INSERT INTO disparo_historial (inscripcion_id, numero, decimas_antes, interior_antes, "
        "decimas_despues, interior_despues, dispositivo) VALUES (?, ?, ?, ?, ?, ?, ?)",
        (inscripcion_id, numero, *antes, *despues, dispositivo))


def inscribir(con, competicion_id: int, modalidad_id: int, deportista_id: int,
              categoria: str = "", dorsal: str = "") -> int:
    comp = con.execute("SELECT * FROM competicion WHERE id = ?", (competicion_id,)).fetchone()
    dep = con.execute("SELECT * FROM deportista WHERE id = ?", (deportista_id,)).fetchone()
    if not comp or not dep:
        raise Error("Competición o deportista no encontrados")
    if not con.execute("SELECT 1 FROM competicion_modalidad WHERE competicion_id = ? "
                       "AND modalidad_id = ?", (competicion_id, modalidad_id)).fetchone():
        raise Error("Esa modalidad no está en la competición")
    if not categoria:
        anio = date.fromisoformat(comp["fecha_inicio"]).year
        categoria = reglas.categoria_por_edad(dep["fecha_nacimiento"], dep["sexo"], anio)
    try:
        cur = con.execute(
            "INSERT INTO inscripcion (competicion_id, modalidad_id, deportista_id, categoria, dorsal) "
            "VALUES (?, ?, ?, ?, ?)",
            (competicion_id, modalidad_id, deportista_id, categoria, dorsal))
    except sqlite3.IntegrityError:
        raise Error("Ese deportista ya está inscrito en esa modalidad")
    return cur.lastrowid


def asignar_puesto(con, entrada_id: int, puesto: int, inscripcion_id: int) -> None:
    entrada = con.execute("SELECT * FROM entrada WHERE id = ?", (entrada_id,)).fetchone()
    insc = con.execute("SELECT * FROM inscripcion WHERE id = ?", (inscripcion_id,)).fetchone()
    if not entrada or not insc or entrada["competicion_id"] != insc["competicion_id"]:
        raise Error("Entrada o inscripción no válidas")
    if puesto < 1:
        raise Error("El puesto debe ser 1 o mayor")
    if con.execute("SELECT 1 FROM asignacion WHERE entrada_id = ? AND puesto = ?",
                   (entrada_id, puesto)).fetchone():
        raise Error(f"El puesto {puesto} ya está ocupado en esta entrada")
    if con.execute("SELECT 1 FROM asignacion WHERE inscripcion_id = ?",
                   (inscripcion_id,)).fetchone():
        raise Error("Esa inscripción ya tiene puesto en otra entrada")
    con.execute("INSERT INTO asignacion (entrada_id, puesto, inscripcion_id) VALUES (?, ?, ?)",
                (entrada_id, puesto, inscripcion_id))


def clasificacion(con, competicion_id: int, modalidad_id: int,
                  categoria: str | None = None) -> list[reglas.Resultado]:
    mod = con.execute("SELECT * FROM modalidad WHERE id = ?", (modalidad_id,)).fetchone()
    sql = ("SELECT i.id, i.categoria, i.dorsal, d.nombre, d.apellidos, d.club, d.licencia, "
           "e.numero AS entrada, a.puesto FROM inscripcion i "
           "JOIN deportista d ON d.id = i.deportista_id "
           "LEFT JOIN asignacion a ON a.inscripcion_id = i.id LEFT JOIN entrada e ON e.id = a.entrada_id "
           "WHERE i.competicion_id = ? AND i.modalidad_id = ?")
    params: list = [competicion_id, modalidad_id]
    if categoria:
        sql += " AND i.categoria = ?"
        params.append(categoria)
    resultados = []
    for f in con.execute(sql, params).fetchall():
        res = reglas.Resultado(f["id"], f"{f['apellidos']}, {f['nombre']}", f["club"], f["categoria"],
                               licencia=f["licencia"], dorsal=f["dorsal"], entrada=f["entrada"],
                               puesto_tiro=f["puesto"])
        reglas.calcular(res, disparos(con, f["id"]), mod["disparos"], mod["disparos_por_serie"])
        resultados.append(res)
    return reglas.clasificar(resultados, mod["desempate"])


def bloques_clasificacion(con, competicion_id: int, por_categoria: bool = True):
    """[(modalidad, categoría o 'General', [Resultado...])] en orden de presentación."""
    bloques = []
    for m in con.execute("SELECT m.* FROM modalidad m JOIN competicion_modalidad cm ON cm.modalidad_id = m.id "
                         "WHERE cm.competicion_id = ? ORDER BY m.nombre", (competicion_id,)).fetchall():
        if por_categoria:
            cats = [r[0] for r in con.execute(
                "SELECT DISTINCT categoria FROM inscripcion WHERE competicion_id = ? AND modalidad_id = ? "
                "ORDER BY categoria", (competicion_id, m["id"]))]
            for cat in cats:
                bloques.append((m, cat, clasificacion(con, competicion_id, m["id"], cat)))
        else:
            res = clasificacion(con, competicion_id, m["id"])
            if res:
                bloques.append((m, "General", res))
    return bloques


def datos_pantalla(con, competicion_id: int, por_categoria: bool = True) -> dict:
    """Datos de la pantalla de campo: puestos de las entradas en curso y clasificación parcial."""
    c = con.execute("SELECT nombre FROM competicion WHERE id = ?", (competicion_id,)).fetchone()
    mods = {m["id"]: m for m in con.execute(
        "SELECT m.* FROM modalidad m JOIN competicion_modalidad cm ON cm.modalidad_id = m.id "
        "WHERE cm.competicion_id = ?", (competicion_id,))}
    entradas = []
    for e in con.execute("SELECT * FROM entrada WHERE competicion_id = ? AND estado = 'en_curso' "
                         "ORDER BY numero", (competicion_id,)).fetchall():
        puestos = []
        for p in con.execute(
                "SELECT a.puesto, i.id, i.modalidad_id, i.categoria, d.nombre, d.apellidos, d.club "
                "FROM asignacion a JOIN inscripcion i ON i.id = a.inscripcion_id "
                "JOIN deportista d ON d.id = i.deportista_id WHERE a.entrada_id = ? ORDER BY a.puesto",
                (e["id"],)).fetchall():
            m = mods[p["modalidad_id"]]
            dec, ps = bool(m["decimales"]), m["disparos_por_serie"]
            dsp = disparos(con, p["id"])
            ultimo = max(dsp) if dsp else 0
            serie = (ultimo - 1) // ps if ultimo else 0
            numeros = range(serie * ps + 1, min((serie + 1) * ps, m["disparos"]) + 1)
            puestos.append({
                "puesto": p["puesto"], "deportista": f"{p['apellidos']}, {p['nombre']}", "club": p["club"],
                "modalidad": m["nombre"], "categoria": p["categoria"],
                "serie": serie + 1, "series": (m["disparos"] + ps - 1) // ps,
                "disparos_serie": [
                    {"valor": reglas.formatear(dsp[n][0], dec) if n in dsp else "",
                     "interior": bool(dsp[n][1]) if n in dsp else False,
                     "ultimo": n == ultimo} for n in numeros],
                "total_serie": reglas.formatear(sum(dsp[n][0] for n in numeros if n in dsp), dec),
                "total": reglas.formatear(sum(v[0] for v in dsp.values()), dec),
                "interiores": sum(v[1] for v in dsp.values()),
                "nombre_interior": reglas.NOMBRE_INTERIOR[m["interiores"]],
                "hechos": len(dsp), "disparos": m["disparos"],
            })
        entradas.append({"numero": e["numero"], "hora_inicio": e["hora_inicio"], "puestos": puestos})
    clasificaciones = []
    for m, cat, filas in bloques_clasificacion(con, competicion_id, por_categoria):
        dec = bool(m["decimales"])
        clasificaciones.append({
            "modalidad": m["nombre"], "categoria": cat,
            "nombre_interior": reglas.NOMBRE_INTERIOR[m["interiores"]],
            "filas": [{"puesto": r.puesto, "deportista": r.nombre, "club": r.club,
                       "total": reglas.formatear(r.total, dec), "interiores": r.interiores,
                       "hechos": sum(1 for _ in disparos(con, r.inscripcion_id)), "disparos": m["disparos"]}
                      for r in filas]})
    return {"competicion": c["nombre"], "entradas": entradas, "clasificaciones": clasificaciones}
