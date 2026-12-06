"""Modalidades precargadas. Son valores de referencia: todo se puede
editar desde el programa. Revisar contra el reglamento vigente."""


def _m(codigo, nombre, tipo, arma, distancia_m, disparos, disparos_por_serie=10,
       decimales=0, interiores="diez", max_disparo=None, desempate=None,
       tiene_final=0, notas=""):
    if max_disparo is None:
        max_disparo = 109 if decimales else 100
    if desempate is None:
        desempate = "issf_decimales" if decimales else "issf_enteros"
    return dict(codigo=codigo, nombre=nombre, tipo=tipo, arma=arma,
                distancia_m=distancia_m, disparos=disparos,
                disparos_por_serie=disparos_por_serie, decimales=decimales,
                interiores=interiores, max_disparo=max_disparo,
                desempate=desempate, tiene_final=tiene_final, notas=notas)


MODALIDADES = [
    # Aire
    _m("CA10", "Carabina aire 10 m", "aire", "larga", 10, 60, decimales=1,
       interiores="ninguno", tiene_final=1),
    _m("PA10", "Pistola aire 10 m", "aire", "corta", 10, 60, tiene_final=1),
    # Fuego, arma larga
    _m("C3P50", "Carabina 50 m 3 posiciones", "fuego", "larga", 50, 60,
       tiene_final=1, notas="20 rodilla, 20 tendido, 20 pie"),
    _m("CT50", "Carabina 50 m tendido", "fuego", "larga", 50, 60, decimales=1,
       interiores="ninguno"),
    _m("F3P300", "Fusil 300 m 3 posiciones", "fuego", "larga", 300, 60,
       notas="20 tendido, 20 pie, 20 rodilla"),
    _m("FT300", "Fusil 300 m tendido", "fuego", "larga", 300, 60),
    _m("BR50", "Bench Rest 50 m", "fuego", "larga", 50, 25, disparos_por_serie=5,
       interiores="v", desempate="interiores",
       notas="Formato a confirmar con el reglamento de Bench Rest"),
    _m("FCO300", "F-Class Open 300 m", "fuego", "larga", 300, 20,
       interiores="v", desempate="interiores",
       notas="Formato y valor máximo a confirmar con el reglamento de F-Class"),
    _m("FCT300", "F-Class F/TR 300 m", "fuego", "larga", 300, 20,
       interiores="v", desempate="interiores",
       notas="Formato y valor máximo a confirmar con el reglamento de F-Class"),
    # Fuego, arma corta
    _m("P25", "Pistola 25 m (deportiva)", "fuego", "corta", 25, 60,
       disparos_por_serie=5, tiene_final=1,
       notas="30 precisión + 30 tiro rápido"),
    _m("PV25", "Pistola velocidad 25 m", "fuego", "corta", 25, 60,
       disparos_por_serie=5, tiene_final=1, notas="2 x 30, series de 8, 6 y 4 s"),
    _m("PE25", "Pistola estándar 25 m", "fuego", "corta", 25, 60,
       disparos_por_serie=5, notas="20 en 150 s, 20 en 20 s, 20 en 10 s"),
    _m("PFC25", "Pistola fuego central 25 m", "fuego", "corta", 25, 60,
       disparos_por_serie=5, notas="30 precisión + 30 tiro rápido"),
    _m("P9MM", "Pistola 9 mm 25 m", "fuego", "corta", 25, 60,
       disparos_por_serie=5, notas="Formato a confirmar con la normativa RFEDETO"),
    _m("PL50", "Pistola libre 50 m", "fuego", "corta", 50, 60),
]
