import pytest

from servidor import reglas
from servidor.reglas import Resultado, calcular, clasificar


def test_leer_valor_decimales():
    assert reglas.leer_valor("10.4", True, 109) == 104
    assert reglas.leer_valor("10,9", True, 109) == 109
    assert reglas.leer_valor("0", True, 109) == 0
    for malo in ["11", "10.95", "0.5", "abc", "-1"]:
        with pytest.raises(reglas.ValorNoValido):
            reglas.leer_valor(malo, True, 109)


def test_leer_valor_enteros():
    assert reglas.leer_valor("9", False, 100) == 90
    with pytest.raises(reglas.ValorNoValido):
        reglas.leer_valor("9.5", False, 100)
    with pytest.raises(reglas.ValorNoValido):
        reglas.leer_valor("11", False, 100)


def test_interior_solo_en_maximo():
    assert reglas.interior_permitido(100, "diez", 100)
    assert not reglas.interior_permitido(90, "diez", 100)
    assert not reglas.interior_permitido(100, "ninguno", 100)
    assert reglas.interior_permitido(50, "v", 50)


def test_categorias():
    assert reglas.categoria_por_edad("2014-05-01", "M", 2026) == "Alevín"
    assert reglas.categoria_por_edad("2010-12-31", "F", 2026) == "Cadete"
    assert reglas.categoria_por_edad("1980-01-01", "M", 2026) == "Senior"
    assert reglas.categoria_por_edad("1980-01-01", "F", 2026) == "Dama"
    assert reglas.categoria_por_edad("1960-01-01", "M", 2026) == "Veterano senior"
    assert reglas.categoria_por_edad("1950-01-01", "F", 2026) == "Dama veterana máster"
    assert reglas.categoria_por_edad(None, "M", 2026) == "Senior"


def _res(nombre, valores, interiores=(), por_serie=2):
    d = {n: (v, 1 if n in interiores else 0) for n, v in enumerate(valores, start=1)}
    return calcular(Resultado(0, nombre, "", ""), d, len(valores), por_serie)


def test_desempate_enteros_por_interiores():
    a = _res("A", [100, 90, 100, 90], interiores={1})
    b = _res("B", [100, 90, 100, 90], interiores={1, 3})
    assert [r.nombre for r in clasificar([a, b], "issf_enteros")] == ["B", "A"]


def test_desempate_enteros_por_ultima_serie():
    a = _res("A", [100, 100, 90, 90])   # series 200, 180
    b = _res("B", [90, 90, 100, 100])   # series 180, 200
    orden = clasificar([a, b], "issf_enteros")
    assert [r.nombre for r in orden] == ["B", "A"]
    assert [r.puesto for r in orden] == [1, 2]


def test_desempate_decimales_ignora_interiores():
    a = _res("A", [104, 100, 100, 100], interiores={1})
    b = _res("B", [100, 100, 100, 104])
    assert [r.nombre for r in clasificar([a, b], "issf_decimales")] == ["B", "A"]


def test_empate_total_comparte_puesto():
    a = _res("Zeta", [100, 100])
    b = _res("Alfa", [100, 100])
    c = _res("Beta", [90, 100])
    orden = clasificar([a, b, c], "interiores")
    assert [(r.nombre, r.puesto) for r in orden] == [("Alfa", 1), ("Zeta", 1), ("Beta", 3)]


def test_incompleto():
    r = calcular(Resultado(0, "", "", ""), {1: (100, 0)}, 2, 2)
    assert not r.completo and r.total == 100
