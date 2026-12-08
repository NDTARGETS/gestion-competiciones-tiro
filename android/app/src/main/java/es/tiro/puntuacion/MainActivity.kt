package es.tiro.puntuacion

import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import es.tiro.puntuacion.vision.blancoDeSerie

private val Azul = Color(0xFF1F3A5F)
private val Verde = Color(0xFF2E7D32)
private val Rojo = Color(0xFFB3261E)
private val Ambar = Color(0xFF9A5B00)

class MainActivity : ComponentActivity() {
    private val vm: PuntuacionViewModel by viewModels()

    private val escaner = registerForActivityResult(ScanContract()) { r ->
        r.contents?.let { vm.leerQr(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Azul)) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFFF6F7F9)) {
                    App(vm) {
                        escaner.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("Escanea el QR de la página Tablets del PC")
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun App(vm: PuntuacionViewModel, escanear: () -> Unit) {
    val p = vm.pantalla
    BackHandler(enabled = p !is Pantalla.Conectar && p !is Pantalla.Competiciones && p !is Pantalla.Entradas) {
        vm.pantalla = when (p) {
            is Pantalla.Puntuar -> vm.estado.paquete?.entradaDe(p.inscripcionId)
                ?.let { Pantalla.Puestos(it.id) } ?: Pantalla.Entradas
            is Pantalla.Camara, is Pantalla.RevisarFoto -> { vm.cerrarFoto(); vm.pantalla }
            else -> Pantalla.Entradas
        }
    }
    Column(Modifier.fillMaxSize()) {
        BarraEstado(vm)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (p) {
                Pantalla.Conectar -> PantallaConectar(vm, escanear)
                Pantalla.Competiciones -> PantallaCompeticiones(vm)
                Pantalla.Entradas -> PantallaEntradas(vm)
                is Pantalla.Puestos -> PantallaPuestos(vm, p.entradaId)
                is Pantalla.Puntuar -> PantallaPuntuar(vm, p.inscripcionId)
                Pantalla.Rechazadas -> PantallaRechazadas(vm)
                is Pantalla.Camara -> PantallaCamara(vm, p.inscripcionId, p.serie)
                is Pantalla.RevisarFoto -> PantallaRevisarFoto(vm, p.inscripcionId, p.serie)
            }
            if (vm.ocupado) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
    vm.mensaje?.let { texto ->
        AlertDialog(
            onDismissRequest = { vm.mensaje = null },
            confirmButton = { TextButton(onClick = { vm.mensaje = null }) { Text("Aceptar") } },
            text = { Text(texto, fontSize = 18.sp) },
        )
    }
    vm.confirmacion?.let { c ->
        AlertDialog(
            onDismissRequest = { vm.confirmacion = null },
            confirmButton = { TextButton(onClick = { vm.confirmacion = null; c.accionSi() }) { Text(c.si) } },
            dismissButton = { TextButton(onClick = { vm.confirmacion = null; c.accionNo() }) { Text(c.no) } },
            text = { Text(c.texto, fontSize = 18.sp) },
        )
    }
}

private fun decodificarLogo(b64: String?): ImageBitmap? = try {
    b64?.let { Base64.decode(it, Base64.DEFAULT) }
        ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
} catch (e: Exception) {
    null
}

@Composable
fun BarraEstado(vm: PuntuacionViewModel) {
    val e = vm.estado
    val logoClub = remember(e.clubLogo) { decodificarLogo(e.clubLogo) }
    Row(
        Modifier.fillMaxWidth().background(Azul).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (logoClub != null) {
            Image(logoClub, contentDescription = null,
                modifier = Modifier.size(36.dp).background(Color.White, RoundedCornerShape(4.dp)).padding(2.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(e.paquete?.nombre ?: e.clubNombre.ifBlank { "NDT Match Score" }, color = Color.White, fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1)
        if (e.emparejada) {
            val (texto, color) = when (vm.conectado) {
                true -> "Conectada" to Color(0xFFA5D6A7)
                false -> "Sin conexión" to Color(0xFFFFCC80)
                null -> "Comprobando…" to Color(0xFFDBE6F5)
            }
            Text(texto, color = color, fontSize = 15.sp)
            if (e.cola.isNotEmpty()) {
                Text("  ·  ${e.cola.size} pendientes", color = Color(0xFFFFCC80), fontSize = 15.sp,
                    modifier = Modifier.clickable { vm.enviarAhora() })
            }
            if (e.rechazadas.isNotEmpty()) {
                Text("  ·  ${e.rechazadas.size} rechazadas", color = Color(0xFFFFAB91), fontSize = 15.sp,
                    modifier = Modifier.clickable { vm.pantalla = Pantalla.Rechazadas })
            }
        }
    }
}

@Composable
fun Titulo(texto: String, sub: String? = null) {
    Column(Modifier.padding(bottom = 12.dp)) {
        Text(texto, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, fontSize = 16.sp, color = Color(0xFF5F6B7A))
    }
}

@Composable
fun PantallaConectar(vm: PuntuacionViewModel, escanear: () -> Unit) {
    var url by remember { mutableStateOf(vm.estado.url ?: "") }
    var clave by remember { mutableStateOf(vm.estado.clave ?: "") }
    var nombre by remember { mutableStateOf(vm.estado.tabletNombre) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Image(painterResource(R.drawable.logo_ndtargets), contentDescription = "NDTargets",
            modifier = Modifier.size(140.dp).align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(16.dp))
        Titulo("Conectar con el PC", "En el PC, abre la página Tablets")
        OutlinedTextField(nombre, { nombre = it }, label = { Text("Nombre de esta tablet") },
            modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            vm.emparejar(vm.estado.url ?: "", vm.estado.clave ?: "", nombre)
            escanear()
        }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
            Text("Escanear QR del PC", fontSize = 20.sp)
        }
        Spacer(Modifier.height(24.dp))
        Text("O escríbelo a mano:", fontSize = 16.sp)
        OutlinedTextField(url, { url = it }, label = { Text("Dirección (ej. 192.168.1.20:8765)") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(clave, { clave = it }, label = { Text("Clave") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { vm.emparejar(url, clave, nombre) }, enabled = url.isNotBlank() && clave.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Conectar", fontSize = 18.sp) }
    }
}

@Composable
fun PantallaCompeticiones(vm: PuntuacionViewModel) {
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Titulo("Elige la competición", "Solo aparecen las que tienen entradas abiertas")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { vm.cargarCompeticiones() }) { Text("Actualizar lista") }
            TextButton(onClick = { vm.pantalla = Pantalla.Conectar }) { Text("Cambiar de PC") }
            val nFotos = remember(vm.versionFotos) { vm.fotos.contarTodas() }
            if (nFotos > 0) TextButton(onClick = { vm.borrarFotosGuardadas() }) { Text("Borrar fotos guardadas ($nFotos)") }
        }
        Spacer(Modifier.height(12.dp))
        if (vm.remotas.isEmpty()) Text("No hay competiciones disponibles. Comprueba la conexión y pulsa Actualizar.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(vm.remotas) { c ->
                val libre = c.ocupadaPor == null
                Card(Modifier.fillMaxWidth().clickable(enabled = libre) { vm.elegir(c.id) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(c.nombre, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text("${c.fecha} · ${c.lugar} · ${c.entradasAbiertas} entradas abiertas", color = Color(0xFF5F6B7A))
                        if (!libre) Text("La está puntuando ${c.ocupadaPor}", color = Ambar)
                    }
                }
            }
        }
    }
}

@Composable
fun PantallaEntradas(vm: PuntuacionViewModel) {
    val p = vm.estado.paquete ?: run { vm.pantalla = Pantalla.Competiciones; return }
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Titulo("Entradas", p.fecha)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { vm.actualizar() }) { Text("Actualizar desde el PC") }
            TextButton(onClick = { vm.dejarCompeticion() }) { Text("Dejar esta competición") }
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(p.entradas) { e ->
                val hechos = e.puestos.sumOf { it.disparos.size }
                val total = e.puestos.sumOf { p.modalidades[it.modalidadId]?.disparos ?: 0 }
                Card(Modifier.fillMaxWidth().clickable { vm.pantalla = Pantalla.Puestos(e.id) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Entrada ${e.numero}" + if (e.horaInicio.isNotBlank()) " · ${e.horaInicio}" else "",
                                fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                            Text("${e.puestos.size} puestos · $hechos de $total disparos", color = Color(0xFF5F6B7A))
                        }
                        Text(when (e.estado) { "en_curso" -> "En curso"; "cerrada" -> "Cerrada"; else -> "Preparada" },
                            color = when (e.estado) { "en_curso" -> Verde; "cerrada" -> Color.Gray; else -> Azul })
                    }
                }
            }
        }
    }
}

@Composable
fun PantallaPuestos(vm: PuntuacionViewModel, entradaId: Int) {
    val p = vm.estado.paquete ?: return
    val e = p.entradas.firstOrNull { it.id == entradaId } ?: return
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        TextButton(onClick = { vm.pantalla = Pantalla.Entradas }) { Text("← Entradas") }
        Titulo("Entrada ${e.numero}", if (e.cerrada) "Cerrada: solo consulta" else "Toca un puesto para puntuar")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(e.puestos) { pu ->
                val m = p.modalidades[pu.modalidadId]
                Card(Modifier.fillMaxWidth().clickable { vm.pantalla = Pantalla.Puntuar(pu.inscripcionId) }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${pu.puesto}", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pu.deportista, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                            Text("${m?.nombre ?: ""} · ${pu.categoria}", color = Color(0xFF5F6B7A))
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(formatear(pu.total, m?.decimales == true), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("${pu.disparos.size}/${m?.disparos ?: 0}", color = Color(0xFF5F6B7A))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PantallaPuntuar(vm: PuntuacionViewModel, inscripcionId: Int) {
    val paquete = vm.estado.paquete ?: return
    val pu = paquete.puesto(inscripcionId) ?: return
    val m = paquete.modalidades[pu.modalidadId] ?: return
    val entrada = paquete.entradaDe(inscripcionId) ?: return
    val soloLectura = entrada.cerrada
    var sel by remember(inscripcionId) {
        mutableStateOf((1..m.disparos).firstOrNull { it !in pu.disparos } ?: m.disparos)
    }
    var entero by remember(inscripcionId) { mutableStateOf<Int?>(null) }
    val conFoto = remember(inscripcionId, vm.versionFotos) { vm.fotos.seriesConFoto(paquete.competicionId, inscripcionId) }

    fun poner(decimas: Int?, interior: Boolean = false) {
        vm.anotar(inscripcionId, sel, decimas, interior)
        entero = null
        if (decimas != null && sel < m.disparos) sel += 1
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.pantalla = Pantalla.Puestos(entrada.id) }) { Text("← Puestos") }
            Spacer(Modifier.weight(1f))
            val idx = entrada.puestos.indexOfFirst { it.inscripcionId == inscripcionId }
            OutlinedButton(enabled = idx > 0, onClick = {
                vm.pantalla = Pantalla.Puntuar(entrada.puestos[idx - 1].inscripcionId)
            }) { Text("◀ Puesto anterior") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(enabled = idx < entrada.puestos.size - 1, onClick = {
                vm.pantalla = Pantalla.Puntuar(entrada.puestos[idx + 1].inscripcionId)
            }) { Text("Puesto siguiente ▶") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${pu.puesto}", fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(64.dp))
            Column(Modifier.weight(1f)) {
                Text(pu.deportista, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                Text("${m.nombre} · ${pu.categoria}", color = Color(0xFF5F6B7A))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(formatear(pu.total, m.decimales), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                if (m.tieneInteriores) Text("${pu.interiores} ${m.nombreInterior}", color = Verde)
            }
        }
        if (soloLectura) Text("La entrada está cerrada: no se puede modificar.", color = Ambar)
        HorizontalDivider(Modifier.padding(vertical = 6.dp))

        // Tarjeta de disparos
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            for (s in 0 until m.series) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("S${s + 1}", modifier = Modifier.width(40.dp), color = Color(0xFF5F6B7A))
                    for (k in 0 until m.porSerie) {
                        val n = s * m.porSerie + k + 1
                        if (n > m.disparos) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            val d = pu.disparos[n]
                            val elegido = n == sel
                            Box(
                                Modifier.weight(1f).padding(2.dp).height(48.dp)
                                    .background(
                                        when {
                                            d?.interior == true -> Color(0xFFE3F4E6)
                                            d != null -> Color.White
                                            else -> Color(0xFFECEFF3)
                                        }, RoundedCornerShape(6.dp))
                                    .border(if (elegido) 3.dp else 1.dp, if (elegido) Azul else Color(0xFFC4CAD2), RoundedCornerShape(6.dp))
                                    .clickable { sel = n; entero = null },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    d?.let { formatear(it.decimas, m.decimales) + if (it.interior) "*" else "" } ?: "$n",
                                    fontSize = if (d != null) 19.sp else 12.sp,
                                    fontWeight = if (d != null) FontWeight.Bold else FontWeight.Normal,
                                    color = if (d != null) Color.Black else Color(0xFF9AA3AE),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    Text(formatear(pu.serie(s, m.porSerie), m.decimales), modifier = Modifier.width(64.dp),
                        textAlign = TextAlign.End, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    if (blancoDeSerie(m.codigo, s) != null) {
                        val hay = s in conFoto
                        TextButton(
                            enabled = hay || !soloLectura,
                            onClick = { if (hay) vm.verFoto(inscripcionId, s) else vm.abrirCamara(inscripcionId, s) },
                            modifier = Modifier.width(96.dp),
                        ) { Text(if (hay) "📷 Ver" else "📷 Foto", fontSize = 15.sp, color = if (hay) Verde else Azul) }
                    }
                }
            }
            if (m.tieneInteriores) Text("* = ${m.nombreInterior}", color = Color(0xFF5F6B7A), fontSize = 13.sp)
        }

        // Teclado
        if (!soloLectura) {
            Text("Disparo $sel" + (entero?.let { " · $it," } ?: ""), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(vertical = 4.dp))
            val maxEntero = m.maxDecimas / 10
            val teclas: List<Pair<String, () -> Unit>> = if (m.decimales && entero != null) {
                val base = entero!!
                (0..9).filter { base * 10 + it <= m.maxDecimas }.map { t ->
                    "$base.$t" to { poner(base * 10 + t) }
                } + listOf("Atrás" to { entero = null })
            } else {
                (maxEntero downTo 0).map { v ->
                    "$v" to { if (m.decimales && v > 0) entero = v else poner(v * 10) }
                } + (if (m.tieneInteriores && !m.decimales) listOf("$maxEntero ${m.nombreInterior}" to { poner(maxEntero * 10, true) }) else emptyList())
            }
            for (fila in teclas.chunked(6)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((etiqueta, accion) in fila) {
                        val destacada = etiqueta.contains(m.nombreInterior) && m.tieneInteriores
                        Button(onClick = accion, modifier = Modifier.weight(1f).height(60.dp).padding(vertical = 3.dp),
                            colors = if (destacada) ButtonDefaults.buttonColors(containerColor = Verde) else ButtonDefaults.buttonColors()) {
                            Text(etiqueta, fontSize = 20.sp, maxLines = 1)
                        }
                    }
                    repeat(6 - fila.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { if (sel > 1) sel -= 1; entero = null }, modifier = Modifier.weight(1f).height(52.dp)) { Text("◀ Anterior") }
                if (m.tieneInteriores) {
                    val d = pu.disparos[sel]
                    OutlinedButton(
                        enabled = d != null && m.interiorPermitido(d.decimas),
                        onClick = { d?.let { vm.anotar(inscripcionId, sel, it.decimas, !it.interior) } },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) { Text(if (d?.interior == true) "Quitar ${m.nombreInterior}" else "Marcar ${m.nombreInterior}") }
                }
                OutlinedButton(onClick = { poner(null) }, modifier = Modifier.weight(1f).height(52.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Rojo)) { Text("Borrar") }
                OutlinedButton(onClick = { if (sel < m.disparos) sel += 1; entero = null }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Siguiente ▶") }
            }
        }
    }
}

@Composable
fun PantallaRechazadas(vm: PuntuacionViewModel) {
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        TextButton(onClick = { vm.pantalla = Pantalla.Entradas }) { Text("← Volver") }
        Titulo("Anotaciones rechazadas por el PC", "Revisa estos disparos con el árbitro en el PC")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.estado.rechazadas) { r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(r.descripcion, fontWeight = FontWeight.SemiBold)
                        Text(r.motivo, color = Rojo)
                    }
                }
            }
        }
        Button(onClick = { vm.descartarRechazadas(); vm.pantalla = Pantalla.Entradas }) { Text("Revisadas, borrar la lista") }
    }
}
