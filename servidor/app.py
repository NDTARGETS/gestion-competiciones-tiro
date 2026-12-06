"""Aplicación web del PC del campo (FastAPI + plantillas)."""
from pathlib import Path
from urllib.parse import quote

from fastapi import FastAPI, File, Form, Request, UploadFile
from fastapi.responses import HTMLResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates

import base64
import secrets
import socket

import segno

from . import acta, api, db, reglas, servicio

BASE = Path(__file__).parent
TIPOS_INTERIOR = {"ninguno": "Ninguno", "diez": "Dieces interiores", "x": "X", "v": "V"}
DESEMPATES = {
    "issf_enteros": "ISSF enteros (interiores, últimas series, últimos disparos)",
    "issf_decimales": "ISSF decimales (últimas series, últimos disparos)",
    "interiores": "Total y número de V/X",
}


def crear_app(ruta_db=None) -> FastAPI:
    con = db.conectar(ruta_db)
    db.inicializar(con)
    app = FastAPI(title="NDT Match Manager")
    app.state.con = con
    app.mount("/static", StaticFiles(directory=BASE / "static"), name="static")
    app.include_router(api.crear_router(con))
    plantillas = Jinja2Templates(directory=BASE / "templates")
    plantillas.env.filters["pts"] = lambda d, dec=False: reglas.formatear(d, bool(dec))
    plantillas.env.globals.update(NOMBRE_INTERIOR=reglas.NOMBRE_INTERIOR,
                                  TIPOS_INTERIOR=TIPOS_INTERIOR, DESEMPATES=DESEMPATES)

    def cfg(clave, defecto=""):
        fila = con.execute("SELECT valor FROM config WHERE clave = ?", (clave,)).fetchone()
        return fila[0] if fila else defecto

    def ver(request, plantilla, **ctx):
        ctx.setdefault("club_nombre", cfg("club_nombre"))
        ctx.setdefault("club_logo", bool(cfg("club_logo")))
        return plantillas.TemplateResponse(request, plantilla, ctx)

    def ir(url):
        return RedirectResponse(url, status_code=303)

    def q(sql, *p):
        return con.execute(sql, p).fetchall()

    def uno(sql, *p):
        return con.execute(sql, p).fetchone()

    # ---------- Inicio ----------
    @app.get("/", response_class=HTMLResponse)
    def inicio(request: Request):
        comps = q("SELECT * FROM competicion ORDER BY fecha_inicio DESC")
        return ver(request, "inicio.html", competiciones=comps)

    # ---------- Deportistas ----------
    @app.get("/deportistas", response_class=HTMLResponse)
    def deportistas(request: Request, buscar: str = ""):
        patron = f"%{buscar}%"
        filas = q("SELECT * FROM deportista WHERE nombre || ' ' || apellidos || ' ' || licencia "
                  "|| ' ' || club LIKE ? ORDER BY apellidos, nombre", patron)
        return ver(request, "deportistas.html", deportistas=filas, buscar=buscar)

    @app.get("/deportistas/nuevo", response_class=HTMLResponse)
    def deportista_nuevo(request: Request):
        return ver(request, "deportista_form.html", d=None)

    @app.get("/deportistas/{did}", response_class=HTMLResponse)
    def deportista_editar(request: Request, did: int):
        return ver(request, "deportista_form.html", d=uno("SELECT * FROM deportista WHERE id = ?", did))

    @app.post("/deportistas/guardar")
    def deportista_guardar(id: int | None = Form(None), nombre: str = Form(...),
                           apellidos: str = Form(...), sexo: str = Form(...),
                           fecha_nacimiento: str = Form(""), dni: str = Form(""),
                           licencia: str = Form(""), club: str = Form(""),
                           email: str = Form(""), telefono: str = Form("")):
        valores = (nombre.strip(), apellidos.strip(), sexo, fecha_nacimiento or None,
                   dni.strip(), licencia.strip(), club.strip(), email.strip(), telefono.strip())
        if id:
            con.execute("UPDATE deportista SET nombre=?, apellidos=?, sexo=?, fecha_nacimiento=?, "
                        "dni=?, licencia=?, club=?, email=?, telefono=? WHERE id=?", (*valores, id))
        else:
            con.execute("INSERT INTO deportista (nombre, apellidos, sexo, fecha_nacimiento, dni, "
                        "licencia, club, email, telefono) VALUES (?,?,?,?,?,?,?,?,?)", valores)
        con.commit()
        return ir("/deportistas")

    # ---------- Modalidades ----------
    @app.get("/modalidades", response_class=HTMLResponse)
    def modalidades(request: Request):
        filas = q("SELECT * FROM modalidad ORDER BY tipo, arma, distancia_m, nombre")
        return ver(request, "modalidades.html", modalidades=filas)

    @app.get("/modalidades/nueva", response_class=HTMLResponse)
    def modalidad_nueva(request: Request):
        return ver(request, "modalidad_form.html", m=None)

    @app.get("/modalidades/{mid}", response_class=HTMLResponse)
    def modalidad_editar(request: Request, mid: int):
        return ver(request, "modalidad_form.html", m=uno("SELECT * FROM modalidad WHERE id = ?", mid))

    @app.post("/modalidades/guardar")
    def modalidad_guardar(id: int | None = Form(None), codigo: str = Form(...),
                          nombre: str = Form(...), tipo: str = Form(...), arma: str = Form(...),
                          distancia_m: int = Form(...), disparos: int = Form(...),
                          disparos_por_serie: int = Form(...), decimales: int = Form(0),
                          interiores: str = Form("diez"), max_disparo: float = Form(10),
                          desempate: str = Form("issf_enteros"), tiene_final: int = Form(0),
                          notas: str = Form(""), activa: int = Form(0)):
        valores = (codigo.strip().upper(), nombre.strip(), tipo, arma, distancia_m, disparos,
                   disparos_por_serie, decimales, interiores, round(max_disparo * 10),
                   desempate, tiene_final, notas.strip(), activa)
        cols = ("codigo, nombre, tipo, arma, distancia_m, disparos, disparos_por_serie, decimales, "
                "interiores, max_disparo, desempate, tiene_final, notas, activa")
        if id:
            asignar = ", ".join(f"{c.strip()} = ?" for c in cols.split(","))
            con.execute(f"UPDATE modalidad SET {asignar} WHERE id = ?", (*valores, id))
        else:
            con.execute(f"INSERT INTO modalidad ({cols}) VALUES ({','.join('?' * 14)})", valores)
        con.commit()
        return ir("/modalidades")

    # ---------- Competiciones ----------
    @app.get("/competiciones/nueva", response_class=HTMLResponse)
    def competicion_nueva(request: Request):
        mods = q("SELECT * FROM modalidad WHERE activa = 1 ORDER BY tipo, arma, nombre")
        return ver(request, "competicion_form.html", modalidades=mods)

    @app.post("/competiciones/guardar")
    async def competicion_guardar(request: Request):
        f = await request.form()
        cur = con.execute(
            "INSERT INTO competicion (nombre, fecha_inicio, fecha_fin, lugar, ambito, notas) "
            "VALUES (?, ?, ?, ?, ?, ?)",
            (f["nombre"].strip(), f["fecha_inicio"], f.get("fecha_fin") or f["fecha_inicio"],
             f.get("lugar", "").strip(), f.get("ambito", "social"), f.get("notas", "").strip()))
        for mid in f.getlist("modalidades"):
            con.execute("INSERT INTO competicion_modalidad VALUES (?, ?)", (cur.lastrowid, int(mid)))
        con.commit()
        return ir(f"/competiciones/{cur.lastrowid}")

    @app.get("/competiciones/{cid}", response_class=HTMLResponse)
    def competicion(request: Request, cid: int, error: str = ""):
        comp = uno("SELECT c.*, t.nombre AS tablet FROM competicion c "
                   "LEFT JOIN tablet t ON t.id = c.tablet_id WHERE c.id = ?", cid)
        mods = q("SELECT m.* FROM modalidad m JOIN competicion_modalidad cm ON cm.modalidad_id = m.id "
                 "WHERE cm.competicion_id = ? ORDER BY m.nombre", cid)
        inscs = q("SELECT i.*, d.nombre, d.apellidos, d.club, m.nombre AS modalidad, "
                  "e.numero AS entrada, a.puesto FROM inscripcion i "
                  "JOIN deportista d ON d.id = i.deportista_id JOIN modalidad m ON m.id = i.modalidad_id "
                  "LEFT JOIN asignacion a ON a.inscripcion_id = i.id "
                  "LEFT JOIN entrada e ON e.id = a.entrada_id "
                  "WHERE i.competicion_id = ? ORDER BY m.nombre, d.apellidos", cid)
        entradas = q("SELECT e.*, COUNT(a.id) AS ocupados FROM entrada e "
                     "LEFT JOIN asignacion a ON a.entrada_id = e.id "
                     "WHERE e.competicion_id = ? GROUP BY e.id ORDER BY e.numero", cid)
        deps = q("SELECT * FROM deportista ORDER BY apellidos, nombre")
        url_tele = f"http://{ip_local()}:{request.url.port or 80}/competiciones/{cid}/pantalla"
        qr_tele = segno.make(url_tele, error="m").svg_inline(scale=4, dark="#1d2430")
        return ver(request, "competicion.html", c=comp, modalidades=mods, inscripciones=inscs,
                   entradas=entradas, deportistas=deps, error=error, url_tele=url_tele, qr_tele=qr_tele)

    @app.post("/competiciones/{cid}/inscribir")
    def inscribir(cid: int, deportista_id: int = Form(...), modalidad_id: int = Form(...),
                  categoria: str = Form(""), dorsal: str = Form("")):
        try:
            servicio.inscribir(con, cid, modalidad_id, deportista_id, categoria.strip(), dorsal.strip())
            con.commit()
        except servicio.Error as e:
            con.rollback()
            return ir(f"/competiciones/{cid}?error={quote(str(e))}")
        return ir(f"/competiciones/{cid}")

    @app.post("/inscripciones/{iid}/borrar")
    def inscripcion_borrar(iid: int):
        cid = uno("SELECT competicion_id FROM inscripcion WHERE id = ?", iid)[0]
        con.execute("DELETE FROM inscripcion WHERE id = ?", (iid,))
        con.commit()
        return ir(f"/competiciones/{cid}")

    @app.post("/competiciones/{cid}/entradas")
    def entrada_nueva(cid: int, hora_inicio: str = Form("")):
        n = uno("SELECT COALESCE(MAX(numero), 0) + 1 FROM entrada WHERE competicion_id = ?", cid)[0]
        cur = con.execute("INSERT INTO entrada (competicion_id, numero, hora_inicio) VALUES (?, ?, ?)",
                          (cid, n, hora_inicio))
        con.commit()
        return ir(f"/entradas/{cur.lastrowid}")

    # ---------- Entradas y puestos ----------
    @app.get("/entradas/{eid}", response_class=HTMLResponse)
    def entrada(request: Request, eid: int, error: str = ""):
        e = uno("SELECT * FROM entrada WHERE id = ?", eid)
        c = uno("SELECT * FROM competicion WHERE id = ?", e["competicion_id"])
        puestos = q("SELECT a.*, d.nombre, d.apellidos, m.nombre AS modalidad, m.disparos, "
                    "i.categoria, (SELECT COUNT(*) FROM disparo x WHERE x.inscripcion_id = i.id) AS hechos "
                    "FROM asignacion a JOIN inscripcion i ON i.id = a.inscripcion_id "
                    "JOIN deportista d ON d.id = i.deportista_id JOIN modalidad m ON m.id = i.modalidad_id "
                    "WHERE a.entrada_id = ? ORDER BY a.puesto", eid)
        libres = q("SELECT i.id, d.nombre, d.apellidos, m.nombre AS modalidad FROM inscripcion i "
                   "JOIN deportista d ON d.id = i.deportista_id JOIN modalidad m ON m.id = i.modalidad_id "
                   "WHERE i.competicion_id = ? AND i.id NOT IN (SELECT inscripcion_id FROM asignacion) "
                   "ORDER BY d.apellidos", e["competicion_id"])
        siguiente = (max((p["puesto"] for p in puestos), default=0) + 1)
        return ver(request, "entrada.html", e=e, c=c, puestos=puestos, libres=libres,
                   siguiente=siguiente, error=error)

    @app.post("/entradas/{eid}/asignar")
    def asignar(eid: int, puesto: int = Form(...), inscripcion_id: int = Form(...)):
        try:
            servicio.asignar_puesto(con, eid, puesto, inscripcion_id)
            con.commit()
        except servicio.Error as e:
            con.rollback()
            return ir(f"/entradas/{eid}?error={quote(str(e))}")
        return ir(f"/entradas/{eid}")

    @app.post("/asignaciones/{aid}/quitar")
    def quitar(aid: int):
        eid = uno("SELECT entrada_id FROM asignacion WHERE id = ?", aid)[0]
        con.execute("DELETE FROM asignacion WHERE id = ?", (aid,))
        con.commit()
        return ir(f"/entradas/{eid}")

    @app.post("/entradas/{eid}/estado")
    def entrada_estado(eid: int, hora_inicio: str = Form(""), estado: str = Form(...)):
        con.execute("UPDATE entrada SET estado = ?, hora_inicio = ? WHERE id = ?",
                    (estado, hora_inicio, eid))
        con.commit()
        return ir(f"/entradas/{eid}")

    # ---------- Puntuación ----------
    def datos_puntuar(iid):
        i = uno("SELECT i.*, d.nombre, d.apellidos, a.puesto, a.entrada_id, e.numero AS entrada, "
                "e.estado FROM inscripcion i JOIN deportista d ON d.id = i.deportista_id "
                "LEFT JOIN asignacion a ON a.inscripcion_id = i.id "
                "LEFT JOIN entrada e ON e.id = a.entrada_id WHERE i.id = ?", iid)
        m = servicio.modalidad_de_inscripcion(con, iid)
        return i, m

    @app.get("/inscripciones/{iid}/puntuar", response_class=HTMLResponse)
    def puntuar(request: Request, iid: int):
        i, m = datos_puntuar(iid)
        dsp = servicio.disparos(con, iid)
        valores = {n: reglas.formatear(v[0], m["decimales"]) for n, v in dsp.items()}
        marcados = {n for n, v in dsp.items() if v[1]}
        res = reglas.calcular(reglas.Resultado(iid, "", "", ""), dsp, m["disparos"], m["disparos_por_serie"])
        return ver(request, "puntuar.html", i=i, m=m, valores=valores, marcados=marcados,
                   res=res, errores=[], guardado=request.query_params.get("ok"))

    @app.post("/inscripciones/{iid}/puntuar", response_class=HTMLResponse)
    async def puntuar_guardar(request: Request, iid: int):
        i, m = datos_puntuar(iid)
        f = await request.form()
        errores, valores, marcados = [], {}, set()
        for n in range(1, m["disparos"] + 1):
            texto = (f.get(f"d{n}") or "").strip()
            interior = f.get(f"i{n}") == "1"
            if texto:
                valores[n] = texto
            if interior:
                marcados.add(n)
            try:
                decimas = reglas.leer_valor(texto, bool(m["decimales"]), m["max_disparo"]) if texto else None
                servicio.guardar_disparo(con, iid, n, decimas, interior)
            except (reglas.ValorNoValido, servicio.Error) as e:
                errores.append(f"Disparo {n}: {e}" if isinstance(e, reglas.ValorNoValido) else str(e))
        if errores:
            con.rollback()
            res = reglas.calcular(reglas.Resultado(iid, "", "", ""), servicio.disparos(con, iid),
                                  m["disparos"], m["disparos_por_serie"])
            return ver(request, "puntuar.html", i=i, m=m, valores=valores, marcados=marcados,
                       res=res, errores=errores, guardado=None)
        con.commit()
        return ir(f"/inscripciones/{iid}/puntuar?ok=1")

    # ---------- Clasificación ----------
    @app.get("/competiciones/{cid}/clasificacion", response_class=HTMLResponse)
    def clasif(request: Request, cid: int, por_categoria: int = 1):
        c = uno("SELECT * FROM competicion WHERE id = ?", cid)
        bloques = servicio.bloques_clasificacion(con, cid, bool(por_categoria))
        return ver(request, "clasificacion.html", c=c, bloques=bloques, por_categoria=por_categoria)

    # ---------- Pantalla de campo ----------
    @app.get("/competiciones/{cid}/pantalla", response_class=HTMLResponse)
    def pantalla(request: Request, cid: int, por_categoria: int = 1):
        c = uno("SELECT * FROM competicion WHERE id = ?", cid)
        return ver(request, "pantalla.html", c=c, por_categoria=por_categoria)

    @app.get("/competiciones/{cid}/pantalla/datos")
    def pantalla_datos(cid: int, por_categoria: int = 1):
        return servicio.datos_pantalla(con, cid, bool(por_categoria))

    # ---------- Acta y exportación ----------
    def nombre_fichero(cid, ext):
        nombre = uno("SELECT nombre FROM competicion WHERE id = ?", cid)[0]
        limpio = "".join(ch if ch.isalnum() else "_" for ch in nombre).strip("_")[:60] or "competicion"
        return f'attachment; filename="acta_{cid}.{ext}"; filename*=UTF-8\'\'{quote(limpio)}.{ext}'

    @app.get("/competiciones/{cid}/acta.pdf")
    def acta_pdf(cid: int, por_categoria: int = 1, descargar: int = 0):
        datos = acta.generar_pdf(con, cid, bool(por_categoria))
        cab = {"Content-Disposition": nombre_fichero(cid, "pdf")} if descargar else {}
        return Response(datos, media_type="application/pdf", headers=cab)

    @app.get("/competiciones/{cid}/resultados.csv")
    def resultados_csv(cid: int, disparos: int = 0):
        return Response(acta.generar_csv(con, cid, bool(disparos)).encode("utf-8"),
                        media_type="text/csv; charset=utf-8",
                        headers={"Content-Disposition": nombre_fichero(cid, "csv")})

    # ---------- Configuración del club ----------
    TIPOS_LOGO = {"image/png", "image/jpeg", "image/svg+xml", "image/webp"}

    @app.get("/configuracion", response_class=HTMLResponse)
    def configuracion(request: Request, error: str = ""):
        return ver(request, "configuracion.html", error=error)

    @app.post("/configuracion")
    async def configuracion_guardar(club_nombre: str = Form(""), quitar_logo: int = Form(0),
                                    logo: UploadFile | None = File(None)):
        con.execute("INSERT OR REPLACE INTO config VALUES ('club_nombre', ?)", (club_nombre.strip(),))
        if quitar_logo:
            con.execute("DELETE FROM config WHERE clave IN ('club_logo', 'club_logo_tipo')")
        elif logo is not None and logo.filename:
            datos = await logo.read()
            if logo.content_type not in TIPOS_LOGO:
                return ir("/configuracion?error=" + quote("El logo debe ser PNG, JPG, SVG o WebP"))
            if len(datos) > 2_000_000:
                return ir("/configuracion?error=" + quote("El logo no puede pasar de 2 MB"))
            con.execute("INSERT OR REPLACE INTO config VALUES ('club_logo', ?)", (base64.b64encode(datos).decode(),))
            con.execute("INSERT OR REPLACE INTO config VALUES ('club_logo_tipo', ?)", (logo.content_type,))
        con.commit()
        return ir("/configuracion")

    @app.get("/logo-club")
    def logo_club():
        datos = cfg("club_logo")
        if not datos:
            return Response(status_code=404)
        return Response(base64.b64decode(datos), media_type=cfg("club_logo_tipo", "image/png"),
                        headers={"Cache-Control": "no-cache"})

    # ---------- Tablets ----------
    @app.get("/tablets", response_class=HTMLResponse)
    def tablets(request: Request):
        clave = uno("SELECT valor FROM config WHERE clave = 'clave_tablets'")[0]
        puerto = request.url.port or 80
        url = f"http://{ip_local()}:{puerto}"
        qr = segno.make(f'{{"url":"{url}","clave":"{clave}"}}', error="m")
        comps = q("SELECT c.id, c.nombre, c.fecha_inicio, t.nombre AS tablet, t.ultima_conexion "
                  "FROM competicion c JOIN tablet t ON t.id = c.tablet_id ORDER BY c.fecha_inicio DESC")
        lista = q("SELECT * FROM tablet ORDER BY ultima_conexion DESC")
        return ver(request, "tablets.html", url=url, clave=clave, competiciones=comps, tablets=lista,
                   qr=qr.svg_inline(scale=6, dark="#1d2430"))

    @app.post("/tablets/nueva-clave")
    def nueva_clave():
        con.execute("UPDATE config SET valor = ? WHERE clave = 'clave_tablets'", (secrets.token_urlsafe(9),))
        con.execute("UPDATE competicion SET tablet_id = NULL")
        con.commit()
        return ir("/tablets")

    @app.post("/competiciones/{cid}/liberar")
    def liberar(cid: int, volver: str = Form("/tablets")):
        con.execute("UPDATE competicion SET tablet_id = NULL WHERE id = ?", (cid,))
        con.commit()
        return ir(volver if volver.startswith("/") else "/tablets")

    return app


def ip_local() -> str:
    """IP del PC en la red local (la que deben usar las tablets)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # no envía nada; solo elige la interfaz
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()
