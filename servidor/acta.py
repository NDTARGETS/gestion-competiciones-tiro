"""Acta de resultados en PDF (para imprimir y firmar) y exportación CSV (para Excel)."""
import base64
import csv
import io
from datetime import datetime
from pathlib import Path

from fpdf import FPDF
from fpdf.fonts import FontFace

from . import reglas, servicio

LOGO_NDT = Path(__file__).parent / "static" / "ndtargets.png"
AZUL = (31, 58, 95)
GRIS = (95, 107, 122)

AMBITOS = {"social": "Social", "local": "Local", "provincial": "Provincial",
           "autonomico": "Autonómico", "nacional": "Nacional"}


def _cfg(con, clave, defecto=""):
    fila = con.execute("SELECT valor FROM config WHERE clave = ?", (clave,)).fetchone()
    return fila[0] if fila else defecto


def _txt(s) -> str:
    """Las fuentes básicas del PDF usan latin-1: se cambian los pocos caracteres que no caben."""
    s = "" if s is None else str(s)
    s = s.replace("–", "-").replace("—", "-").replace("’", "'").replace("“", '"').replace("”", '"')
    return s.encode("latin-1", "replace").decode("latin-1")


def _fecha(iso: str) -> str:
    try:
        return datetime.strptime(iso, "%Y-%m-%d").strftime("%d/%m/%Y")
    except (TypeError, ValueError):
        return iso or ""


class _Acta(FPDF):
    def __init__(self, titulo_pie: str):
        super().__init__(orientation="L", unit="mm", format="A4")
        self.titulo_pie = titulo_pie
        self.set_margins(12, 12, 12)
        self.set_auto_page_break(True, margin=16)
        self.alias_nb_pages()

    def footer(self):
        self.set_y(-12)
        self.set_font("Helvetica", size=7.5)
        self.set_text_color(*GRIS)
        if LOGO_NDT.exists():
            self.image(str(LOGO_NDT), x=self.l_margin, y=self.get_y() - 1, h=6)
        self.set_x(self.l_margin + 8)
        self.cell(120, 5, _txt("NDT Match Manager · by NDTargets"))
        self.cell(0, 5, _txt(f"{self.titulo_pie} · Página {self.page_no()} de {{nb}}"), align="R")


def generar_pdf(con, cid: int, por_categoria: bool = True) -> bytes:
    c = con.execute("SELECT * FROM competicion WHERE id = ?", (cid,)).fetchone()
    club = _cfg(con, "club_nombre")
    pdf = _Acta(_txt(c["nombre"]))
    pdf.set_title(_txt(f"Acta - {c['nombre']}"))
    pdf.set_author(_txt(club or "NDT Match Manager"))
    pdf.add_page()

    # Cabecera: logo del club, club y datos de la competición
    x_texto = pdf.l_margin
    logo = _cfg(con, "club_logo")
    if logo:
        try:
            pdf.image(io.BytesIO(base64.b64decode(logo)), x=pdf.l_margin, y=pdf.t_margin, h=24)
            x_texto += 30
        except Exception:
            pass  # un logo que el PDF no sabe pintar no impide sacar el acta
    pdf.set_xy(x_texto, pdf.t_margin)
    pdf.set_text_color(*GRIS)
    pdf.set_font("Helvetica", "B", 11)
    if club:
        pdf.cell(0, 6, _txt(club), new_x="LMARGIN", new_y="NEXT")
        pdf.set_x(x_texto)
    pdf.set_text_color(*AZUL)
    pdf.set_font("Helvetica", "B", 17)
    pdf.cell(0, 8, "ACTA DE RESULTADOS", new_x="LMARGIN", new_y="NEXT")
    pdf.set_x(x_texto)
    pdf.set_text_color(0)
    pdf.set_font("Helvetica", "B", 12)
    pdf.cell(0, 6, _txt(c["nombre"]), new_x="LMARGIN", new_y="NEXT")
    pdf.set_x(x_texto)
    pdf.set_font("Helvetica", size=9.5)
    fechas = _fecha(c["fecha_inicio"]) + ("" if c["fecha_fin"] == c["fecha_inicio"] else f" al {_fecha(c['fecha_fin'])}")
    datos = [f"Fecha: {fechas}"]
    if c["lugar"]:
        datos.append(f"Lugar: {c['lugar']}")
    datos.append(f"Ámbito: {AMBITOS.get(c['ambito'], c['ambito'])}")
    pdf.cell(0, 5, _txt("   ·   ".join(datos)), new_x="LMARGIN", new_y="NEXT")
    pdf.set_y(max(pdf.get_y(), pdf.t_margin + 26) + 3)
    pdf.set_draw_color(*AZUL)
    pdf.set_line_width(0.5)
    pdf.line(pdf.l_margin, pdf.get_y(), pdf.w - pdf.r_margin, pdf.get_y())
    pdf.ln(4)

    bloques = servicio.bloques_clasificacion(con, cid, por_categoria)
    if not bloques:
        pdf.set_font("Helvetica", "I", 10)
        pdf.cell(0, 8, "No hay inscripciones en esta competición.")
    hay_incompletos = False
    ancho = pdf.w - pdf.l_margin - pdf.r_margin
    for m, cat, filas in bloques:
        n_series = len(filas[0].series) if filas else 0
        con_int = m["interiores"] != "ninguno"
        general = cat == "General"
        nombre_int = reglas.NOMBRE_INTERIOR[m["interiores"]]

        # Título del bloque; si no cabe con al menos tres filas, a la página siguiente
        if pdf.get_y() > pdf.h - 16 - 30:
            pdf.add_page()
        pdf.set_font("Helvetica", "B", 11.5)
        pdf.set_text_color(*AZUL)
        pdf.cell(0, 7, _txt(f"{m['nombre']} · {cat}"), new_x="LMARGIN", new_y="NEXT")
        pdf.set_font("Helvetica", size=8)
        pdf.set_text_color(*GRIS)
        detalle = (f"{m['disparos']} disparos · {'décimas' if m['decimales'] else 'enteros'}"
                   f" · {len(filas)} {'deportista' if len(filas) == 1 else 'deportistas'}")
        pdf.cell(0, 4.5, _txt(detalle), new_x="LMARGIN", new_y="NEXT")
        pdf.set_text_color(0)
        pdf.ln(1)

        cab = ["Pto.", "Deportista", "Club", "Licencia"] + (["Categoría"] if general else []) \
            + [f"S{i + 1}" for i in range(n_series)] + ["Total"] + ([nombre_int] if con_int else [])
        fijos = {"Pto.": 10, "Licencia": 20, "Categoría": 24, "Total": 15, nombre_int: 12}
        w_serie = 10.5 if n_series <= 6 else 9
        resto = ancho - sum(fijos[k] for k in cab if k in fijos) - w_serie * n_series
        anchos = []
        for k in cab:
            if k in fijos:
                anchos.append(fijos[k])
            elif k == "Deportista":
                anchos.append(resto * 0.6)
            elif k == "Club":
                anchos.append(resto * 0.4)
            else:
                anchos.append(w_serie)
        alin = ["C", "L", "L", "L"] + (["L"] if general else []) + ["R"] * (n_series + 1 + (1 if con_int else 0))

        pdf.set_font("Helvetica", size=8.5)
        pdf.set_draw_color(205, 210, 216)
        pdf.set_line_width(0.2)
        with pdf.table(col_widths=anchos, text_align=alin, line_height=5.2, first_row_as_headings=True,
                       headings_style=FontFace(emphasis="BOLD", fill_color=(232, 237, 244), color=AZUL),
                       cell_fill_color=(247, 248, 250), cell_fill_mode="ROWS", borders_layout="HORIZONTAL_LINES",
                       repeat_headings=1) as tabla:
            fila = tabla.row()
            for k in cab:
                fila.cell(_txt(k))
            for r in filas:
                hay_incompletos |= not r.completo
                fila = tabla.row()
                fila.cell(str(r.puesto))
                fila.cell(_txt(r.nombre + ("" if r.completo else " *")))
                fila.cell(_txt(r.club))
                fila.cell(_txt(r.licencia))
                if general:
                    fila.cell(_txt(r.categoria))
                for s in r.series:
                    fila.cell(reglas.formatear(s, bool(m["decimales"])))
                fila.cell(reglas.formatear(r.total, bool(m["decimales"])), style=FontFace(emphasis="BOLD"))
                if con_int:
                    fila.cell(str(r.interiores))
        pdf.ln(5)

    if hay_incompletos:
        pdf.set_font("Helvetica", "I", 8)
        pdf.set_text_color(*GRIS)
        pdf.cell(0, 5, "* Puntuación incompleta: faltan disparos por anotar.", new_x="LMARGIN", new_y="NEXT")
        pdf.set_text_color(0)

    # Observaciones y firmas
    if pdf.get_y() > pdf.h - 16 - 48:
        pdf.add_page()
    pdf.ln(3)
    pdf.set_font("Helvetica", "B", 9.5)
    pdf.cell(0, 6, "Observaciones / incidencias", new_x="LMARGIN", new_y="NEXT")
    pdf.set_draw_color(*GRIS)
    y = pdf.get_y()
    pdf.rect(pdf.l_margin, y, ancho, 16)
    pdf.set_y(y + 24)
    firmas = ["Director/a de tiro", "Jurado de clasificación", "Árbitro / Juez"]
    w = ancho / len(firmas)
    y = pdf.get_y() + 12
    for i, f in enumerate(firmas):
        x = pdf.l_margin + i * w
        pdf.line(x + 8, y, x + w - 8, y)
        pdf.set_xy(x, y + 1)
        pdf.set_font("Helvetica", size=8.5)
        pdf.cell(w, 5, _txt(f"{f} (nombre y firma)"), align="C")
    pdf.set_y(y + 9)
    pdf.set_font("Helvetica", size=7.5)
    pdf.set_text_color(*GRIS)
    pdf.cell(0, 5, _txt(f"Acta generada el {datetime.now().strftime('%d/%m/%Y a las %H:%M')}"), align="R")
    return bytes(pdf.output())


def generar_csv(con, cid: int, con_disparos: bool = False) -> str:
    """CSV separado por ';' (lo que espera Excel en español), con BOM para que respete las tildes."""
    salida = io.StringIO()
    salida.write("﻿")
    w = csv.writer(salida, delimiter=";", lineterminator="\r\n")
    c = con.execute("SELECT * FROM competicion WHERE id = ?", (cid,)).fetchone()
    bloques = servicio.bloques_clasificacion(con, cid, por_categoria=True)
    max_series = max((len(f[0].series) for _, _, f in bloques if f), default=0)
    max_disp = max((m["disparos"] for m, _, f in bloques if f), default=0)
    cab = ["Competición", "Fecha", "Modalidad", "Categoría", "Puesto", "Deportista", "Licencia", "Club",
           "Dorsal", "Entrada", "Puesto de tiro"] + [f"S{i + 1}" for i in range(max_series)] \
        + ["Total", "Interiores", "Completo"]
    if con_disparos:
        cab += [f"D{i + 1}" for i in range(max_disp)]
    w.writerow(cab)
    for m, cat, filas in bloques:
        dec = bool(m["decimales"])
        # En Excel español la coma es el separador decimal
        fmt = (lambda d: reglas.formatear(d, dec).replace(".", ","))
        for r in filas:
            fila = [c["nombre"], _fecha(c["fecha_inicio"]), m["nombre"], cat, r.puesto, r.nombre, r.licencia,
                    r.club, r.dorsal, r.entrada or "", r.puesto_tiro or ""]
            fila += [fmt(s) for s in r.series] + [""] * (max_series - len(r.series))
            fila += [fmt(r.total), r.interiores, "Sí" if r.completo else "No"]
            if con_disparos:
                anotados = servicio.disparos(con, r.inscripcion_id)  # los no anotados quedan vacíos
                fila += [fmt(anotados[n][0]) + ("*" if anotados[n][1] else "") if n in anotados else ""
                         for n in range(1, m["disparos"] + 1)]
            w.writerow(fila)
    return salida.getvalue()
