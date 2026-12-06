package es.tiro.puntuacion

import android.app.Application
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
}

class PuntuacionViewModel(app: Application) : AndroidViewModel(app) {
    private val almacen = Almacen(app)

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
        conPc { api -> withContext(Dispatchers.IO) { api.soltar(p.competicionId) } }
        cambiar(estado.copy(paquete = null))
        pantalla = Pantalla.Competiciones
        cargarCompeticiones()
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
