# NDT Match · by NDTargets

Sistema para gestionar las competiciones de tiro olímpico del club:

- **NDT Match Manager**, programa del PC del campo (carpeta `servidor/`): base de datos local SQLite, deportistas,
  modalidades de aire y fuego (arma corta y larga), competiciones, inscripciones, entradas y puestos,
  puntuación disparo a disparo y clasificaciones con desempates.
- **NDT Match Score**, app Android (carpeta `android/`): puntuar en los puestos sin conexión y enviar al PC al
  recuperar la wifi. El APK se publica automáticamente en *Releases* en cada cambio.

## Arrancar el programa del PC

Necesita Python 3.11 o superior.

```
python -m venv .venv
.venv\Scripts\activate          # en Windows  (en Linux/Mac: source .venv/bin/activate)
pip install -r requirements.txt
python iniciar.py
```

Se abre el navegador en `http://localhost:8765`. La base de datos se guarda en
`competiciones_tiro.sqlite3` dentro de la carpeta del usuario (se puede cambiar con la variable
`TIRO_DB`). Para hacer copia de seguridad basta con copiar ese fichero con el programa cerrado.

La primera vez, Windows preguntará si permite que Python use la red: hay que marcar
**Redes privadas** y aceptar, para que las tablets puedan conectarse.

## Cómo se usa

1. **Deportistas**: alta con fecha de nacimiento y sexo; la categoría (normativa RFEDETO) se calcula sola.
2. **Modalidades**: vienen precargadas las ISSF/RFEDETO, Bench Rest y F-Class. Se pueden editar
   (disparos, disparos por serie, décimas o enteros, valor máximo, tipo de interiores y desempate).
3. **Competición**: se crea con sus modalidades; se inscriben deportistas.
4. **Entradas**: se crean tandas, se asignan puestos y se cambia el estado (preparada, en curso, cerrada).
5. **Puntuar**: disparo a disparo, marcando dieces interiores, X o V según la modalidad. Enter pasa
   al siguiente disparo. Cada corrección queda registrada. Una entrada cerrada no admite cambios.
6. **Clasificación**: por modalidad y categoría, o general.
   - **Acta en PDF**: botón en la competición y en la clasificación. Lleva el logo del club, la
     clasificación por modalidad y categoría, observaciones y firmas. Se abre en el navegador para
     imprimir o guardar.
   - **Exportar CSV**: abre directamente en Excel (separado por `;`, decimales con coma). Hay una
     versión con cada disparo (los interiores van marcados con `*`).
7. **Pantalla de campo**: botón en la competición. Se abre en una pestaña nueva para ponerla a
   pantalla completa (F11) en una tele o monitor. Muestra cada puesto de las entradas *en curso* con su
   serie actual disparo a disparo y el total, y abajo la clasificación provisional, que va pasando
   páginas si hay muchas modalidades o categorías. Se actualiza sola cada 3 segundos.
8. **Tablets**: en la página *Tablets* aparece un QR para emparejar la app de puntuación. Cada
   competición la puntúa una sola tablet a la vez; si hay varias competiciones a la vez, cada
   tablet toma la suya. Desde el PC se puede liberar una competición para pasarla a otra tablet.

## Puntuar con foto (blancos de 25 m)

En las modalidades de pistola de 25 m (precisión y velocidad) cada serie de la tarjeta de la tablet
tiene un botón **📷 Foto**. El teclado sigue igual: el árbitro elige en cada serie cómo puntuar.

1. Se encuadra el blanco con la guía (el cuadro es el cartón y el círculo la zona negra) y se hace la foto.
   El botón de luz enciende el flash de la tablet si hace falta. Con **Autocaptura** (activada por
   defecto) la app mira la imagen continuamente y hace la foto sola cuando el negro está centrado, del
   tamaño de la guía, de frente y la tablet lleva un segundo quieta y enfocada (la guía se pone verde y
   se llena un arco de progreso). Vale para precisión y velocidad; se puede desactivar y usar el botón.
2. La app busca la zona negra y mide las líneas blancas de los anillos para situar el centro y la escala
   (corrige la perspectiva y el papel algo doblado). Dentro del negro los agujeros se reconocen por el
   anillo claro del papel roto; los parches negros grandes y los números impresos se ignoran (un
   impacto justo encima de un número hay que añadirlo a mano). Calcula el valor de cada impacto: si
   el borde del agujero toca la línea, vale el valor superior.
   El tamaño del agujero depende del calibre: .22 LR (5,6 mm) o, en fuego central, .32, .38 o 9 mm (se elige en
   la pantalla y la app lo recuerda para ese tirador).
3. Se muestran los impactos sobre la foto, con el borde del negro y el anillo del 10 tal como los ha medido.
   En ámbar los dudosos (cerca de una línea o posibles dobles). El árbitro puede tocar un impacto para
   cambiar su valor, marcar o quitar el diez interior, o quitarlo; o tocar un punto vacío para añadir uno.
4. **Aceptar y anotar la serie** anota los 5 disparos de mayor a menor (los que falten, 0) y guarda la foto.
   Lo anotado se puede corregir después con el teclado como siempre.

Qué blanco se usa en cada serie: P25 y PFC25 precisión en las series 1 a 6 y velocidad en las 7 a 12;
PV25 velocidad; PE25 y P9MM precisión. Se puede cambiar en la pantalla de la foto.

Las fotos quedan en la tablet en `Android/data/es.tiro.puntuacion/files/Pictures/fotos/competicion_<id>/`
(una por serie, con un `.json` de lo anotado). Al dejar la competición la app pregunta si se borran; también
se pueden borrar desde la lista de competiciones.

## Reglas de puntuación

- Las puntuaciones se guardan en décimas (10.4 → 104) para evitar errores de redondeo.
- Desempates:
  - *ISSF enteros*: total, dieces interiores, última serie hacia atrás, último disparo hacia atrás.
  - *ISSF decimales*: total, última serie hacia atrás, último disparo hacia atrás.
  - *Interiores* (Bench Rest, F-Class): total y número de V/X.
- Los formatos precargados son valores de referencia: revisarlos contra el reglamento vigente.

## Pruebas

```
pip install -r requirements-dev.txt
python -m pytest
```
