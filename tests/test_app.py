import pytest
from fastapi.testclient import TestClient

from servidor.app import crear_app


@pytest.fixture
def cli(tmp_path):
    return TestClient(crear_app(tmp_path / "t.sqlite3"))


def _id_modalidad(cli, codigo):
    return cli.app.state.con.execute("SELECT id FROM modalidad WHERE codigo = ?", (codigo,)).fetchone()[0]


def _preparar(cli):
    con = cli.app.state.con
    cli.post("/deportistas/guardar", data={"nombre": "Ana", "apellidos": "López", "sexo": "F",
                                           "fecha_nacimiento": "1990-03-01", "club": "Club A"})
    cli.post("/deportistas/guardar", data={"nombre": "Luis", "apellidos": "Pérez", "sexo": "M",
                                           "fecha_nacimiento": "2010-06-01"})
    pa, ca = _id_modalidad(cli, "PA10"), _id_modalidad(cli, "CA10")
    r = cli.post("/competiciones/guardar", data={"nombre": "Tirada social", "fecha_inicio": "2026-12-13",
                                                 "modalidades": [str(pa), str(ca)]}, follow_redirects=False)
    cid = int(r.headers["location"].rsplit("/", 1)[1])
    cli.post(f"/competiciones/{cid}/inscribir", data={"deportista_id": 1, "modalidad_id": pa})
    cli.post(f"/competiciones/{cid}/inscribir", data={"deportista_id": 2, "modalidad_id": pa})
    cli.post(f"/competiciones/{cid}/inscribir", data={"deportista_id": 1, "modalidad_id": ca})
    return con, cid, pa, ca


def test_modalidades_precargadas(cli):
    r = cli.get("/modalidades")
    assert r.status_code == 200
    for nombre in ["Carabina aire 10 m", "Pistola aire 10 m", "Bench Rest 50 m", "F-Class Open 300 m"]:
        assert nombre in r.text


def test_flujo_completo(cli):
    con, cid, pa, ca = _preparar(cli)
    cats = dict(con.execute("SELECT deportista_id, categoria FROM inscripcion WHERE modalidad_id = ?", (pa,)).fetchall())
    assert cats == {1: "Dama", 2: "Cadete"}

    # Inscripción duplicada -> error visible
    r = cli.post(f"/competiciones/{cid}/inscribir", data={"deportista_id": 1, "modalidad_id": pa})
    assert "ya est" in r.text

    # Entrada con dos puestos; puesto repetido rechazado
    r = cli.post(f"/competiciones/{cid}/entradas", data={"hora_inicio": "10:00"}, follow_redirects=False)
    eid = int(r.headers["location"].rsplit("/", 1)[1])
    i1, i2 = [f[0] for f in con.execute("SELECT id FROM inscripcion WHERE modalidad_id = ? ORDER BY deportista_id", (pa,))]
    cli.post(f"/entradas/{eid}/asignar", data={"puesto": 1, "inscripcion_id": i1})
    r = cli.post(f"/entradas/{eid}/asignar", data={"puesto": 1, "inscripcion_id": i2})
    assert "ya est" in r.text and "ocupado" in r.text
    cli.post(f"/entradas/{eid}/asignar", data={"puesto": 2, "inscripcion_id": i2})
    assert "Puntuar" in cli.get(f"/entradas/{eid}").text

    # Puntuación: 60 disparos de 10 para Ana con 3 interiores, 9 para Luis
    datos = {f"d{n}": "10" for n in range(1, 61)} | {"i1": "1", "i2": "1", "i3": "1"}
    assert "Guardado" in cli.post(f"/inscripciones/{i1}/puntuar", data=datos).text
    cli.post(f"/inscripciones/{i2}/puntuar", data={f"d{n}": "9" for n in range(1, 61)})

    # Valor no válido: nada se guarda
    r = cli.post(f"/inscripciones/{i2}/puntuar", data={"d1": "10.5"})
    assert "sin decimales" in r.text
    assert con.execute("SELECT decimas FROM disparo WHERE inscripcion_id = ? AND numero = 1", (i2,)).fetchone()[0] == 90

    # Interior en un 9 -> rechazado
    r = cli.post(f"/inscripciones/{i2}/puntuar", data={f"d{n}": "9" for n in range(1, 61)} | {"i5": "1"})
    assert "interior" in r.text

    r = cli.get(f"/competiciones/{cid}/clasificacion?por_categoria=0")
    assert r.text.index("López") < r.text.index("Pérez")
    assert ">600<" in r.text and ">540<" in r.text

    # Corrección queda en el historial
    datos["d60"] = "8"
    cli.post(f"/inscripciones/{i1}/puntuar", data=datos)
    h = con.execute("SELECT decimas_antes, decimas_despues FROM disparo_historial WHERE inscripcion_id = ? AND numero = 60 ORDER BY id", (i1,)).fetchall()
    assert [tuple(x) for x in h] == [(None, 100), (100, 80)]

    # Entrada cerrada: no se puede modificar
    cli.post(f"/entradas/{eid}/estado", data={"estado": "cerrada", "hora_inicio": "10:00"})
    r = cli.post(f"/inscripciones/{i1}/puntuar", data=datos | {"d60": "10"})
    assert "cerrada" in r.text
    assert con.execute("SELECT decimas FROM disparo WHERE inscripcion_id = ? AND numero = 60", (i1,)).fetchone()[0] == 80


def test_carabina_decimales(cli):
    con, cid, pa, ca = _preparar(cli)
    i = con.execute("SELECT id FROM inscripcion WHERE modalidad_id = ?", (ca,)).fetchone()[0]
    cli.post(f"/inscripciones/{i}/puntuar", data={"d1": "10.4", "d2": "9,8"})
    r = cli.get(f"/competiciones/{cid}/clasificacion")
    assert "20.2" in r.text


def test_paginas_cargan(cli):
    _preparar(cli)
    for url in ["/", "/deportistas", "/deportistas/nuevo", "/deportistas/1", "/modalidades",
                "/modalidades/nueva", "/modalidades/1", "/competiciones/nueva", "/competiciones/1"]:
        assert cli.get(url).status_code == 200, url


PNG_1x1 = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000"
                        "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082")


def test_configuracion_club(cli):
    assert cli.get("/logo-club").status_code == 404
    cli.post("/configuracion", data={"club_nombre": "Club de Tiro Ejemplo"},
             files={"logo": ("logo.png", PNG_1x1, "image/png")})
    r = cli.get("/")
    assert "Club de Tiro Ejemplo" in r.text and 'src="/logo-club"' in r.text
    r = cli.get("/logo-club")
    assert r.status_code == 200 and r.content == PNG_1x1 and r.headers["content-type"] == "image/png"
    r = cli.post("/configuracion", data={"club_nombre": "X"}, files={"logo": ("a.txt", b"hola", "text/plain")})
    assert "PNG" in r.text
    cli.post("/configuracion", data={"club_nombre": "X", "quitar_logo": "1"})
    assert cli.get("/logo-club").status_code == 404
