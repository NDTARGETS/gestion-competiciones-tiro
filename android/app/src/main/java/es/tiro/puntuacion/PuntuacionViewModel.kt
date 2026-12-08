package es.tiro.puntuacion

import android.app.Application
import android.graphics.Bitmap
import es.tiro.puntuacion.vision.Calibre
import es.tiro.puntuacion.vision.Detector
import es.tiro.puntuacion.vision.Deteccion
import es.tiro.puntuacion.vision.Gris
import es.tiro.puntuacion.vision.Impacto
import es.tiro.puntuacion.vision.TipoBlanco
import es.tiro.puntuacion.vision.blancoDeSerie
import es.tiro.puntuacion.vision.calibresDe
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID

sealed interface Pantalla {
    data object Conectar : Pantalla
    data object Competiciones : Pantalla
    data object Entradas : Pantalla
    data class Puestos(val entradaId: Int) : Pantalla
    data class Puntuar(val inscripcionId: Int) : Pantalla
    data object Rechazadas : Pantalla
    data class Camara(val inscripcionId: Int, val serie: Int) : Pantalla
    data class RevisarFoto(val inscripcionId: Int, val serie: Int) : Pantalla
}

/** Foto de una serie que el árbitro está revisando. */
class FotoSerie(
    val inscripcionId: Int,
    val serie: Int,
    val bitmap: Bitmap,
    val deteccion: Deteccion,
    /** Ya está guardada en la tablet (se ha abierto una foto de antes). */
    val guardada: Boolean,
)

/** Pregunta de sí o no antes de hacer algo. */
class Confirmacion(val texto: String, val si: String, val no: String, val accionSi: () -> Unit, val accionNo: () -> Unit = {})

class PuntuacionViewModel(app: Application) : AndroidViewModel(app) {
    private val almacen = Almacen(app)
    val fotos = Fotos(app)

    var estado by mutableStateOf(almacen.cargar())
        private set
    /** null = todavía no se sabe; true/false = se ha podido hablar con el PC. */
    var conectado by mutableStateOf<Boolean?>(null)
        private set
    var mensaje by mutableStateOf<String?>(null)
    var ocupado by mutableStateOf(false)
        private set
    var remotas by mutableStateOf<List<CompeticionRemota>>(emptyList())
        private set
    var confirmacion by mutableStateOf<Confirmacion?>(null)
    var foto by mutableStateOf<FotoSerie?>(null)
        private set
    var procesandoFoto by mutableStateOf(false)
        private set
    /** Cambia cada vez que se guarda o borra una foto, para refrescar los iconos. */
    var versionFotos by mutableStateOf(0)
        private set
    /** Autocaptura activada (se recuerda mientras la app está abierta). */
    var autocaptura = true
    /** Calibre elegido por inscripción (fuego central). */
    private val calibres = mutableMapOf<Int, Calibre>()
    var pantalla by mutableStateOf(
        when {
            !estado.emparejada -> Pantalla.Conectar
            estado.paquete != null -> Pantalla.Entradas
            else -> Pantalla.Competiciones
        }
    )

    private val despertar = Channel<Unit>(Channel.CONFLATED)

    init {
        // Bucle de sincronización: envía la cola en cuanto hay conexión.
        viewModelScope.launch {
            while (isActive) {
                sincronizar()
                val espera = if (estado.cola.isNotEmpty()) 3_000L else 10_000L
                withTimeoutOrNull(espera) { despertar.receive() }
            }
        }
        if (estado.emparejada && estado.paquete == null) cargarCompeticiones()
    }

    private fun cambiar(nuevo: Estado) {
        estado = nuevo
        almacen.guardar(nuevo)
    }

    private fun cliente(): ApiCliente? {
        val e = estado
        if (!e.emparejada) return null
        return ApiCliente(e.url!!, e.clave!!, e.tabletId, e.tabletNombre)
    }

    /** Ejecuta una llamada al PC mostrando el indicador de carga y los errores. */
    private fun conPc(accion: suspend (ApiCliente) -> Unit) {
        val api = cliente() ?: return
        viewModelScope.launch {
            ocupado = true
            try {
                accion(api)
                conectado = true
            } catch (e: ErrorApi) {
                conectado = true
                mensaje = e.message
            } catch (e: Exception) {
                conectado = false
                mensaje = "No se puede conectar con el PC. Comprueba la wifi."
            } finally {
                ocupado = false
            }
        }
    }

    // ---------- Emparejar ----------

    fun leerQr(texto: String) {
        try {
            val o = JSONObject(texto)
            emparejar(o.getString("url"), o.getString("clave"), estado.tabletNombre)
        } catch (e: Exception) {
            mensaje = "Ese QR no es el del PC de competiciones"
        }
    }

    fun emparejar(url: String, clave: String, nombre: String) {
        var u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
        cambiar(estado.copy(url = u.trimEnd('/'), clave = clave.trim(), tabletNombre = nombre.trim().ifBlank { "Tablet" }))
        conPc { api ->
            val (club, logo) = withContext(Dispatchers.IO) { api.hola(); api.club() }
            cambiar(estado.copy(clubNombre = club, clubLogo = logo))
            mensaje = "Conectada con el PC"
            pantalla = if (estado.paquete != null) Pantalla.Entradas else Pantalla.Competiciones
            if (estado.paquete == null) cargarCompeticiones()
        }
    }

    // ---------- Competiciones ----------

    fun cargarCompeticiones() = conPc { api ->
        val (lista, club) = withContext(Dispatchers.IO) { api.competiciones() to runCatching { api.club() }.getOrNull() }
        remotas = lista
        if (club != null) cambiar(estado.copy(clubNombre = club.first, clubLogo = club.second))
    }

    fun elegir(cid: Int) {
        val actual = estado.paquete
        if (actual != null && actual.competicionId != cid && estado.cola.isNotEmpty()) {
            mensaje = "Antes hay que enviar ${estado.cola.size} anotaciones pendientes al PC"
            return
        }
        conPc { api ->
            val paquete = withContext(Dispatchers.IO) {
                if (actual != null && actual.competicionId != cid) runCatching { api.soltar(actual.competicionId) }
                api.tomar(cid)
                api.paquete(cid)
            }
            cambiar(estado.copy(paquete = estado.cola.fold(paquete) { p, op -> p.aplicar(op) }))
            pantalla = Pantalla.Entradas
        }
    }

    /** Vuelve a descargar la competición (por si el PC ha cambiado puestos o entradas). */
    fun actualizar() {
        val cid = estado.paquete?.competicionId ?: return
        conPc { api ->
            val paquete = withContext(Dispatchers.IO) { api.paquete(cid) }
            // Lo que aún no se ha enviado se mantiene por encima de lo que dice el PC.
            cambiar(estado.copy(paquete = estado.cola.fold(paquete) { p, op -> p.aplicar(op) }))
        }
    }

    fun dejarCompeticion() {
        val p = estado.paquete ?: return
        if (estado.cola.isNotEmpty()) {
            mensaje = "Quedan ${estado.cola.size} anotaciones sin enviar. Conéctate a la wifi del club antes de dejar la competición."
            return
        }
        val n = fotos.contar(p.competicionId)
        val dejar = {
            conPc { api -> withContext(Dispatchers.IO) { api.soltar(p.competicionId) } }
            cambiar(estado.copy(paquete = null))
            pantalla = Pantalla.Competiciones
            cargarCompeticiones()
        }
        if (n == 0) dejar()
        else confirmacion = Confirmacion(
            "Hay $n fotos de blancos de esta competición en la tablet. ¿Ha terminado la competición y se pueden borrar?",
            "Borrar las fotos", "Conservarlas",
            accionSi = { fotos.borrar(p.competicionId); versionFotos++; dejar() },
            accionNo = { dejar() },
        )
    }

    fun borrarFotosGuardadas() {
        val n = fotos.contarTodas()
        if (n == 0) return
        confirmacion = Confirmacion("¿Borrar las $n fotos de blancos guardadas en la tablet?", "Borrar", "Cancelar",
            accionSi = { fotos.borrarTodas(); versionFotos++ })
    }

    fun olvidarPc() {
        if (estado.cola.isNotEmpty()) {
            mensaje = "Quedan ${estado.cola.size} anotaciones sin enviar"
            return
        }
        cambiar(estado.copy(url = null, clave = null, paquete = null))
        pantalla = Pantalla.Conectar
    }

    // ---------- Puntuar ----------

    fun anotar(inscripcionId: Int, numero: Int, decimas: Int?, interior: Boolean) {
        val p = estado.paquete ?: return
        val puesto = p.puesto(inscripcionId) ?: return
        val m = p.modalidades[puesto.modalidadId] ?: return
        if (p.entradaDe(inscripcionId)?.cerrada == true) {
            mensaje = "La entrada está cerrada"
            return
        }
        if (numero !in 1..m.disparos) return
        if (decimas != null && !m.valorValido(decimas)) {
            mensaje = "Valor no válido"
            return
        }
        val conInterior = decimas != null && interior && m.interiorPermitido(decimas)
        val previo = puesto.disparos[numero]
        if (previo != null && decimas != null && previo == Disparo(decimas, conInterior)) return
        if (previo == null && decimas == null) return
        val op = Operacion(UUID.randomUUID().toString(), inscripcionId, numero, decimas, conInterior)
        cambiar(estado.copy(paquete = p.aplicar(op), cola = estado.cola + op))
        despertar.trySend(Unit)
    }

    // ---------- Puntuar con foto ----------

    fun calibresPara(inscripcionId: Int): Pair<List<Calibre>, Calibre> {
        val p = estado.paquete
        val m = p?.puesto(inscripcionId)?.let { p.modalidades[it.modalidadId] }
        val lista = calibresDe(m?.codigo ?: "")
        return lista to (calibres[inscripcionId]?.takeIf { it in lista } ?: lista.first())
    }

    fun tipoBlanco(inscripcionId: Int, serie: Int): TipoBlanco? {
        val p = estado.paquete ?: return null
        val m = p.puesto(inscripcionId)?.let { p.modalidades[it.modalidadId] } ?: return null
        return blancoDeSerie(m.codigo, serie)
    }

    fun abrirCamara(inscripcionId: Int, serie: Int) {
        pantalla = Pantalla.Camara(inscripcionId, serie)
    }

    private fun porSerie(inscripcionId: Int): Int {
        val p = estado.paquete ?: return 5
        return p.puesto(inscripcionId)?.let { p.modalidades[it.modalidadId] }?.porSerie ?: 5
    }

    /** La cámara ha hecho la foto: se reduce, se analiza y se pasa a revisar. */
    fun fotoHecha(inscripcionId: Int, serie: Int, original: Bitmap) {
        val tipo = tipoBlanco(inscripcionId, serie) ?: TipoBlanco.PRECISION
        val calibre = calibresPara(inscripcionId).second
        viewModelScope.launch {
            procesandoFoto = true
            try {
                val (bmp, d) = withContext(Dispatchers.Default) {
                    val bmp = reducir(original, 3000)
                    bmp to analizar(bmp, tipo, calibre.mm, porSerie(inscripcionId))
                }
                foto = FotoSerie(inscripcionId, serie, bmp, d, guardada = false)
                pantalla = Pantalla.RevisarFoto(inscripcionId, serie)
            } catch (e: OutOfMemoryError) {
                mensaje = "No hay memoria suficiente para analizar la foto"
            } finally {
                procesandoFoto = false
            }
        }
    }

    /** Abre la foto guardada de una serie. */
    fun verFoto(inscripcionId: Int, serie: Int) {
        val cid = estado.paquete?.competicionId ?: return
        viewModelScope.launch {
            procesandoFoto = true
            try {
                val cargada = withContext(Dispatchers.IO) { fotos.cargar(cid, inscripcionId, serie) }
                if (cargada == null) { mensaje = "No se puede abrir la foto"; return@launch }
                val (bmp, guardada) = cargada
                val d = guardada ?: withContext(Dispatchers.Default) {
                    analizar(bmp, tipoBlanco(inscripcionId, serie) ?: TipoBlanco.PRECISION,
                        calibresPara(inscripcionId).second.mm, porSerie(inscripcionId))
                }
                foto = FotoSerie(inscripcionId, serie, bmp, d, guardada = true)
                pantalla = Pantalla.RevisarFoto(inscripcionId, serie)
            } finally {
                procesandoFoto = false
            }
        }
    }

    /** El árbitro cambia el tipo de blanco o el calibre: se vuelve a analizar la foto. */
    fun reanalizar(tipo: TipoBlanco, calibre: Calibre) {
        val f = foto ?: return
        calibres[f.inscripcionId] = calibre
        viewModelScope.launch {
            procesandoFoto = true
            try {
                val d = withContext(Dispatchers.Default) { analizar(f.bitmap, tipo, calibre.mm, porSerie(f.inscripcionId)) }
                foto = FotoSerie(f.inscripcionId, f.serie, f.bitmap, d, f.guardada)
            } finally {
                procesandoFoto = false
            }
        }
    }

    /**
     * Anota la serie con los impactos que ha dejado el árbitro (de mayor a menor;
     * los que faltan son ceros) y guarda la foto en la tablet.
     */
    fun aceptarFoto(impactos: List<Impacto>) {
        val f = foto ?: return
        val p = estado.paquete ?: return
        val pu = p.puesto(f.inscripcionId) ?: return
        val m = p.modalidades[pu.modalidadId] ?: return
        if (impactos.size > m.porSerie) {
            mensaje = "Hay ${impactos.size} impactos y la serie es de ${m.porSerie}"
            return
        }
        val valores = impactos.sortedWith(compareByDescending<Impacto> { it.valor }.thenByDescending { it.interior })
        val primero = f.serie * m.porSerie + 1
        for (k in 0 until m.porSerie) {
            val n = primero + k
            if (n > m.disparos) break
            val i = valores.getOrNull(k)
            val decimas = (i?.valor ?: 0) * 10
            anotar(f.inscripcionId, n, decimas.coerceAtMost(m.maxDecimas), i?.interior == true && m.tieneInteriores)
        }
        val cid = p.competicionId
        val d = f.deteccion.copy(impactos = valores)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (f.guardada) fotos.guardarDeteccion(cid, f.inscripcionId, f.serie, d)
                else fotos.guardar(cid, f.inscripcionId, f.serie, f.bitmap, d)
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { mensaje = "La serie está anotada, pero no se ha podido guardar la foto" }
            }
            withContext(Dispatchers.Main) { versionFotos++ }
        }
        foto = null
        pantalla = Pantalla.Puntuar(f.inscripcionId)
    }

    fun cerrarFoto() {
        val f = foto
        foto = null
        pantalla = f?.let { Pantalla.Puntuar(it.inscripcionId) } ?: (pantalla.let {
            when (it) {
                is Pantalla.Camara -> Pantalla.Puntuar(it.inscripcionId)
                is Pantalla.RevisarFoto -> Pantalla.Puntuar(it.inscripcionId)
                else -> Pantalla.Entradas
            }
        })
    }

    private fun reducir(b: Bitmap, lado: Int): Bitmap {
        val mayor = maxOf(b.width, b.height)
        if (mayor <= lado) return b
        val f = lado.toDouble() / mayor
        val r = Bitmap.createScaledBitmap(b, (b.width * f).toInt(), (b.height * f).toInt(), true)
        if (r !== b) b.recycle()
        return r
    }

    private fun analizar(b: Bitmap, tipo: TipoBlanco, calibreMm: Double, esperados: Int): Deteccion {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return Detector.detectar(Gris.deArgb(b.width, b.height, px), tipo, calibreMm, esperados)
    }

    fun enviarAhora() {
        despertar.trySend(Unit)
    }

    fun descartarRechazadas() = cambiar(estado.copy(rechazadas = emptyList()))

    private suspend fun sincronizar() {
        val api = cliente() ?: return
        val pendientes = estado.cola.take(100)
        try {
            val resultados = withContext(Dispatchers.IO) {
                if (pendientes.isEmpty()) { api.hola(); emptyList() } else api.enviar(pendientes)
            }
            conectado = true
            if (resultados.isEmpty()) return
            val porId = pendientes.associateBy { it.opId }
            val hechos = resultados.map { it.opId }.toSet()
            val nuevos = resultados.filter { !it.aceptada }.mapNotNull { r ->
                porId[r.opId]?.let { op -> Rechazo(op, r.motivo, describir(op)) }
            }
            cambiar(estado.copy(cola = estado.cola.filter { it.opId !in hechos },
                                rechazadas = estado.rechazadas + nuevos))
            if (nuevos.isNotEmpty()) {
                mensaje = "El PC ha rechazado ${nuevos.size} anotaciones"
                actualizar()
            }
        } catch (e: ErrorApi) {
            conectado = true
            if (e.codigo == 401) mensaje = e.message
        } catch (e: Exception) {
            conectado = false
        }
    }

    private fun describir(op: Operacion): String {
        val p = estado.paquete ?: return "Disparo ${op.numero}"
        val puesto = p.puesto(op.inscripcionId) ?: return "Disparo ${op.numero}"
        val m = p.modalidades[puesto.modalidadId]
        val valor = op.decimas?.let { formatear(it, m?.decimales == true) } ?: "borrado"
        return "Puesto ${puesto.puesto} · ${puesto.deportista} · disparo ${op.numero}: $valor"
    }
}
