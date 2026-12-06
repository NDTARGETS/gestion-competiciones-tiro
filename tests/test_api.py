import pytest
from fastapi.testclient import TestClient

from servidor.app import crear_app
from tests.test_app import _preparar


@pytest.fixture
def cli(tmp_path):
    return TestClient(crear_app(tmp_path / "t.sqlite3"))


def _cab(cli, tablet="tab-1", nombre="Tablet 1"):
    clave = cli.app.state.con.execute("SELECT valor FROM config WHERE clave = 'clave_tablets'").fetchone()[0]
    return {"X-Clave": clave, "X-Tablet": tablet, "X-Tablet-Nombre": nombre}


def _con_entrada(cli):
    con, cid, pa, ca = _preparar(cli)
    r = cli.post(f"/competiciones/{cid}/entradas", data={"hora_inicio": "10:00"}, follow_redirects=False)
    eid = int(r.headers["location"].rsplit("/", 1)[1])
    ins = [f[0] for f in con.execute("SELECT id FROM inscripcion ORDER BY id")]
    for puesto, i in enumerate(ins, start=1):
        cli.post(f"/entradas/{eid}/asignar", data={"puesto": puesto, "inscripcion_id": i})
    return con, cid, eid, ins


def test_clave_incorrecta(cli):
    assert cli.get("/api/hola", headers={"X-Clave": "mala", "X-Tablet": "x"}).status_code == 401
    assert cli.get("/api/hola", headers=_cab(cli)).json()["tablet"] == "Tablet 1"


def test_una_tablet_por_competicion(cli):
    con, cid, eid, ins = _con_entrada(cli)
    h1, h2 = _cab(cli), _cab(cli, "tab-2", "Tablet 2")
    lista = cli.get("/api/competiciones", headers=h1).json()
    assert [c["id"] for c in lista] == [cid]

    assert cli.get(f"/api/competiciones/{cid}/paquete", headers=h1).status_code == 409
    assert cli.post(f"/api/competiciones/{cid}/tomar", headers=h1).status_code == 200
    r = cli.post(f"/api/competiciones/{cid}/tomar", headers=h2)
    assert r.status_code == 409 and "Tablet 1" in r.json()["detail"]
    assert cli.get("/api/competiciones", headers=h2).json()[0]["ocupada_por"] == "Tablet 1"
    assert "Tablet 1" in cli.get(f"/competiciones/{cid}").text

    # El PC la libera y la puede tomar la otra
    cli.post(f"/competiciones/{cid}/liberar", data={"volver": "/tablets"})
    assert cli.post(f"/api/competiciones/{cid}/tomar", headers=h2).status_code == 200


def test_paquete_y_envio(cli):
    con, cid, eid, ins = _con_entrada(cli)
    h = _cab(cli)
    cli.post(f"/api/competiciones/{cid}/tomar", headers=h)
    p = cli.get(f"/api/competiciones/{cid}/paquete", headers=h).json()
    assert p["competicion"]["nombre"] == "Tirada social"
    assert len(p["entradas"]) == 1 and len(p["entradas"][0]["puestos"]) == 3
    mods = {m["codigo"]: m for m in p["modalidades"]}
    assert mods["CA10"]["decimales"] and mods["CA10"]["max_decimas"] == 109
    assert mods["PA10"]["nombre_interior"] == "10 int."

    i = ins[0]  # Ana, pistola aire
    ops = [{"op_id": "a1", "inscripcion_id": i, "numero": 1, "decimas": 100, "interior": True},
           {"op_id": "a2", "inscripcion_id": i, "numero": 2, "decimas": 95},       # sin decimales
           {"op_id": "a3", "inscripcion_id": i, "numero": 2, "decimas": 90},
           {"op_id": "a4", "inscripcion_id": i, "numero": 3, "decimas": 80, "interior": True}]
    res = cli.post("/api/disparos", headers=h, json={"ops": ops}).json()["resultados"]
    assert [r["estado"] for r in res] == ["aceptada", "rechazada", "aceptada", "rechazada"]

    # Reenvío de la misma cola: no duplica ni registra de nuevo
    n_hist = con.execute("SELECT COUNT(*) FROM disparo_historial").fetchone()[0]
    res = cli.post("/api/disparos", headers=h, json={"ops": ops[:1]}).json()["resultados"]
    assert res[0]["estado"] == "aceptada"
    assert con.execute("SELECT COUNT(*) FROM disparo_historial").fetchone()[0] == n_hist
    assert con.execute("SELECT dispositivo FROM disparo WHERE inscripcion_id = ? AND numero = 1", (i,)).fetchone()[0] == "Tablet 1"

    # Borrado de un disparo desde la tablet
    cli.post("/api/disparos", headers=h, json={"ops": [{"op_id": "a5", "inscripcion_id": i, "numero": 2, "decimas": None}]})
    assert con.execute("SELECT COUNT(*) FROM disparo WHERE inscripcion_id = ?", (i,)).fetchone()[0] == 1

    # El paquete devuelve lo ya puntuado
    p = cli.get(f"/api/competiciones/{cid}/paquete", headers=h).json()
    assert p["entradas"][0]["puestos"][0]["disparos"] == [{"numero": 1, "decimas": 100, "interior": True}]


def test_envio_rechazado_si_otra_tablet_o_cerrada(cli):
    con, cid, eid, ins = _con_entrada(cli)
    h1, h2 = _cab(cli), _cab(cli, "tab-2", "Tablet 2")
    cli.post(f"/api/competiciones/{cid}/tomar", headers=h1)
    r = cli.post("/api/disparos", headers=h2, json={"ops": [{"op_id": "b1", "inscripcion_id": ins[0], "numero": 1, "decimas": 100}]})
    assert r.json()["resultados"][0]["estado"] == "rechazada"

    cli.post(f"/entradas/{eid}/estado", data={"estado": "cerrada", "hora_inicio": "10:00"})
    r = cli.post("/api/disparos", headers=h1, json={"ops": [{"op_id": "b2", "inscripcion_id": ins[0], "numero": 1, "decimas": 100}]})
    assert "cerrada" in r.json()["resultados"][0]["motivo"]


def test_pagina_tablets(cli):
    r = cli.get("/tablets")
    assert r.status_code == 200 and "<svg" in r.text
    clave = cli.app.state.con.execute("SELECT valor FROM config WHERE clave = 'clave_tablets'").fetchone()[0]
    assert clave in r.text
    cli.post("/tablets/nueva-clave")
    assert clave not in cli.get("/tablets").text


def test_club(cli):
    from tests.test_app import PNG_1x1
    assert cli.get("/api/club", headers=_cab(cli)).json() == {"nombre": "", "logo": None}
    cli.post("/configuracion", data={"club_nombre": "Club Ejemplo"}, files={"logo": ("l.png", PNG_1x1, "image/png")})
    r = cli.get("/api/club", headers=_cab(cli)).json()
    assert r["nombre"] == "Club Ejemplo" and r["logo"]
