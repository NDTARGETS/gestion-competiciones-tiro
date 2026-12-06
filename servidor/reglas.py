"""Reglas de puntuación, categorías y clasificación (sin base de datos)."""
from dataclasses import dataclass, field
from datetime import date

# Normativa nacional de precisión RFEDETO 2025. Edad = años cumplidos en el
# año natural de la competición. (edad mínima, nombre masculino, femenino)
CATEGORIAS = [
    (9, "Alevín", "Alevín"),
    (13, "Infantil", "Infantil"),
    (15, "Cadete", "Cadete"),
    (17, "Juvenil", "Juvenil"),
    (19, "Junior", "Junior"),
    (22, "Senior", "Dama"),
    (55, "Veterano", "Dama veterana"),
    (64, "Veterano senior", "Dama veterana senior"),
    (72, "Veterano máster", "Dama veterana máster"),
]


def categoria_por_edad(fecha_nacimiento: str | None, sexo: str, anio: int) -> str:
    if not fecha_nacimiento:
        return "Senior" if sexo == "M" else "Dama"
    edad = anio - date.fromisoformat(fecha_nacimiento).year
    elegida = CATEGORIAS[0]
    for cat in CATEGORIAS:
        if edad >= cat[0]:
            elegida = cat
    return elegida[1] if sexo == "M" else elegida[2]


NOMBRE_INTERIOR = {"diez": "10 int.", "x": "X", "v": "V", "ninguno": ""}


class ValorNoValido(ValueError):
    pass


def leer_valor(texto: str, decimales: bool, max_decimas: int) -> int:
    """Convierte lo tecleado ('10.4', '9', '10,2') en décimas validadas."""
    texto = texto.strip().replace(",", ".")
    try:
        valor = float(texto)
    except ValueError:
        raise ValorNoValido(f"'{texto}' no es una puntuación")
    decimas = round(valor * 10)
    if abs(valor * 10 - decimas) > 1e-6:
        raise ValorNoValido(f"{texto}: como mucho un decimal")
    if not decimales and decimas % 10:
        raise ValorNoValido(f"{texto}: esta modalidad se puntúa sin decimales")
    if decimas < 0 or decimas > max_decimas:
        raise ValorNoValido(f"{texto}: fuera de rango (0 a {max_decimas / 10:g})")
    if decimales and 0 < decimas < 10:
        raise ValorNoValido(f"{texto}: con decimales el mínimo es 1.0 (o 0)")
    return decimas


def formatear(decimas: int, decimales: bool) -> str:
    return f"{decimas / 10:.1f}" if decimales else str(decimas // 10)


def interior_permitido(decimas: int, interiores: str, max_decimas: int) -> bool:
    """Solo un disparo del valor máximo entero puede ser interior (10 int., X, V)."""
    if interiores == "ninguno":
        return False
    return decimas >= (max_decimas // 10) * 10


@dataclass
class Resultado:
    inscripcion_id: int
    nombre: str
    club: str
    categoria: str
    total: int = 0                      # décimas
    interiores: int = 0
    series: list[int] = field(default_factory=list)  # décimas por serie
    disparos: list[int] = field(default_factory=list)
    puesto: int = 0
    completo: bool = False
    licencia: str = ""
    dorsal: str = ""
    entrada: int | None = None
    puesto_tiro: int | None = None
    interior_por_disparo: list[bool] = field(default_factory=list)


def calcular(res: Resultado, disparos: dict[int, tuple[int, int]],
             n_disparos: int, por_serie: int) -> Resultado:
    """disparos: {numero: (decimas, interior)}."""
    res.disparos = [disparos.get(n, (0, 0))[0] for n in range(1, n_disparos + 1)]
    res.total = sum(res.disparos)
    res.interiores = sum(disparos.get(n, (0, 0))[1] for n in range(1, n_disparos + 1))
    res.interior_por_disparo = [bool(disparos.get(n, (0, 0))[1]) for n in range(1, n_disparos + 1)]
    res.series = [sum(res.disparos[i:i + por_serie]) for i in range(0, n_disparos, por_serie)]
    res.completo = all(n in disparos for n in range(1, n_disparos + 1))
    return res


def clave_desempate(res: Resultado, regla: str) -> tuple:
    """Clave de orden (mayor es mejor) según la regla de la modalidad.

    issf_enteros: total, dieces interiores, última serie hacia atrás,
                  último disparo hacia atrás.
    issf_decimales: total, última serie hacia atrás, último disparo hacia atrás.
    interiores (Bench Rest, F-Class): total, número de V/X.
    """
    atras_series = tuple(reversed(res.series))
    atras_disparos = tuple(reversed(res.disparos))
    if regla == "issf_enteros":
        return (res.total, res.interiores, atras_series, atras_disparos)
    if regla == "issf_decimales":
        return (res.total, atras_series, atras_disparos)
    return (res.total, res.interiores)


def clasificar(resultados: list[Resultado], regla: str) -> list[Resultado]:
    """Ordena y asigna puestos. Si siguen empatados, comparten puesto."""
    ordenados = sorted(resultados, key=lambda r: r.nombre)  # empates: por nombre
    ordenados.sort(key=lambda r: clave_desempate(r, regla), reverse=True)
    anterior = None
    for i, r in enumerate(ordenados, start=1):
        clave = clave_desempate(r, regla)
        r.puesto = anterior[1] if anterior and anterior[0] == clave else i
        anterior = (clave, r.puesto)
    return ordenados
