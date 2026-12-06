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
