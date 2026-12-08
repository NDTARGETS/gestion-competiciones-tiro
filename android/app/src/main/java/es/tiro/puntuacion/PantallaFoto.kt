@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package es.tiro.puntuacion

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import es.tiro.puntuacion.vision.Detector
import es.tiro.puntuacion.vision.Gris
import es.tiro.puntuacion.vision.Impacto
import java.util.concurrent.Executors
import es.tiro.puntuacion.vision.TipoBlanco
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private val AzulF = Color(0xFF1F3A5F)
private val VerdeF = Color(0xFF2E7D32)
private val AmbarF = Color(0xFFE0A100)
private val RojoF = Color(0xFFB3261E)

// ---------------------------------------------------------------- Cámara

@Composable
fun PantallaCamara(vm: PuntuacionViewModel, inscripcionId: Int, serie: Int) {
    val ctx = LocalContext.current
    val paquete = vm.estado.paquete ?: return
    val pu = paquete.puesto(inscripcionId) ?: return
    val tipo = vm.tipoBlanco(inscripcionId, serie) ?: TipoBlanco.PRECISION
    var permiso by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val pedir = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permiso = it }
    if (!permiso) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("La app necesita la cámara para puntuar con foto.", fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            Button(onClick = { pedir.launch(Manifest.permission.CAMERA) }) { Text("Permitir la cámara") }
            TextButton(onClick = { vm.cerrarFoto() }) { Text("Volver") }
        }
        return
    }

    val lifecycle = LocalLifecycleOwner.current
    val captura = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
    }
    var camara by remember { mutableStateOf<Camera?>(null) }
    var linterna by remember { mutableStateOf(false) }
    var disparando by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(vm.autocaptura) }
    var encuadre by remember { mutableStateOf<Detector.Encuadre?>(null) }
    var seguidos by remember { mutableStateOf(0) }
    val necesarios = 6 // fotogramas seguidos bien encuadrados y quietos (~1 s)

    fun disparar() {
        if (disparando || camara == null) return
        disparando = true
        captura.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bmp = try { girada(image) } finally { image.close() }
                vm.fotoHecha(inscripcionId, serie, bmp)
            }
            override fun onError(exception: ImageCaptureException) {
                disparando = false
                seguidos = 0
                vm.mensaje = "No se ha podido hacer la foto: ${exception.message}"
            }
        })
    }

    // Análisis de la vista previa para la autocaptura
    val hilo = remember { Executors.newSingleThreadExecutor() }
    val principal = remember { ContextCompat.getMainExecutor(ctx) }
    val analisis = remember {
        ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build().also { a ->
            var anterior: Detector.Encuadre? = null
            var mejorNitidez = 0.0
            a.setAnalyzer(hilo) { img ->
                val r = try { Detector.comprobarEncuadre(grisDe(img), tipo) } catch (e: Exception) { null } finally { img.close() }
                principal.execute {
                    if (r == null) return@execute
                    mejorNitidez = max(mejorNitidez * 0.98, r.nitidez)
                    val previo = anterior
                    val quieto = previo != null && previo.listo &&
                        hypot(r.cx - previo.cx, r.cy - previo.cy) < 0.006 && kotlin.math.abs(r.radio - previo.radio) < 0.006
                    val nitido = r.nitidez >= mejorNitidez * 0.75 && r.nitidez > 25
                    seguidos = if (r.listo && quieto && nitido) seguidos + 1 else 0
                    anterior = r
                    encuadre = if (r.listo && !nitido) r.copy(mensaje = "Mantén la tablet quieta para enfocar") else r
                    if (auto && seguidos >= necesarios) disparar()
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { c ->
                PreviewView(c).apply {
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    val futuro = ProcessCameraProvider.getInstance(c)
                    futuro.addListener({
                        val proveedor = futuro.get()
                        val preview = Preview.Builder().build().also { it.setSurfaceProvider(surfaceProvider) }
                        display?.rotation?.let { captura.targetRotation = it }
                        proveedor.unbindAll()
                        camara = proveedor.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, captura, analisis)
                    }, ContextCompat.getMainExecutor(c))
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        DisposableEffect(Unit) {
            onDispose {
                runCatching { ProcessCameraProvider.getInstance(ctx).get().unbindAll() }
                analisis.clearAnalyzer()
                hilo.shutdown()
            }
        }
        // Guía de encuadre: el cartón del blanco y la zona negra
        Canvas(Modifier.fillMaxSize()) {
            val lado = min(size.width, size.height) * 0.86f
            val esquina = Offset((size.width - lado) / 2, (size.height - lado) / 2)
            val listo = encuadre?.listo == true
            val guia = if (listo) Color(0xFF00E676) else Color(0xFF7FDBFF)
            drawRect(if (listo) guia else Color.White, esquina, Size(lado, lado), style = Stroke(3.dp.toPx()))
            val radioNegro = lado / 2 * (tipo.radioNegroMm / 275.0).toFloat()
            drawCircle(guia, radioNegro, center, style = Stroke(if (listo) 4.dp.toPx() else 2.dp.toPx()))
            drawLine(guia, center - Offset(20f, 0f), center + Offset(20f, 0f), 2f)
            drawLine(guia, center - Offset(0f, 20f), center + Offset(0f, 20f), 2f)
            if (auto && seguidos > 0) {
                // Progreso de la autocaptura alrededor del círculo
                drawArc(Color(0xFF00E676), -90f, 360f * min(1f, seguidos / necesarios.toFloat()), false,
                    center - Offset(radioNegro + 14.dp.toPx(), radioNegro + 14.dp.toPx()),
                    Size(2 * (radioNegro + 14.dp.toPx()), 2 * (radioNegro + 14.dp.toPx())), style = Stroke(6.dp.toPx()))
            }
        }
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000)).padding(12.dp)) {
            Text("Puesto ${pu.puesto} · ${pu.deportista} · Serie ${serie + 1} · Blanco de ${tipo.nombre.lowercase()}",
                color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("Ajusta el blanco al cuadro y el negro al círculo. De frente, sin sombras ni reflejos.",
                color = Color(0xFFDDE6F0), fontSize = 15.sp)
        }
        encuadre?.let { en ->
            Text(if (auto || !en.listo) en.mensaje else "Bien encuadrado: pulsa FOTO",
                color = if (en.listo) Color(0xFF00E676) else Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center).padding(top = 260.dp)
                    .background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 6.dp))
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { vm.cerrarFoto() }) { Text("Cancelar", color = Color.White) }
            Box(
                Modifier.size(84.dp).background(if (disparando) Color.Gray else Color.White, CircleShape)
                    .clickable(enabled = !disparando && camara != null) { disparar() },
                contentAlignment = Alignment.Center,
            ) { Text("FOTO", color = AzulF, fontWeight = FontWeight.Bold) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Autocaptura", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                Switch(checked = auto, onCheckedChange = { auto = it; vm.autocaptura = it; seguidos = 0 })
            }
            OutlinedButton(onClick = {
                linterna = !linterna
                camara?.cameraControl?.enableTorch(linterna)
            }) { Text(if (linterna) "Apagar luz" else "Encender luz", color = Color.White) }
        }
        if (vm.procesandoFoto) {
            Column(Modifier.align(Alignment.Center).background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text("Buscando impactos…", color = Color.White)
            }
        }
    }
}

/** Plano de luminancia (Y) del fotograma de análisis como imagen en gris. */
private fun grisDe(img: ImageProxy): Gris {
    val plano = img.planes[0]
    val buf = plano.buffer
    val fila = plano.rowStride
    val paso = plano.pixelStride
    val w = img.width
    val h = img.height
    val out = ByteArray(w * h)
    for (y in 0 until h) {
        if (paso == 1) {
            buf.position(y * fila)
            buf.get(out, y * w, w)
        } else for (x in 0 until w) out[y * w + x] = buf.get(y * fila + x * paso)
    }
    return Gris(w, h, out)
}

private fun girada(image: ImageProxy): Bitmap {
    val bmp = image.toBitmap()
    val grados = image.imageInfo.rotationDegrees
    if (grados == 0) return bmp
    val m = Matrix().apply { postRotate(grados.toFloat()) }
    val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    if (r !== bmp) bmp.recycle()
    return r
}

// ---------------------------------------------------------------- Revisión

@Composable
fun PantallaRevisarFoto(vm: PuntuacionViewModel, inscripcionId: Int, serie: Int) {
    val f = vm.foto
    val paquete = vm.estado.paquete
    val pu = paquete?.puesto(inscripcionId)
    val m = pu?.let { paquete.modalidades[it.modalidadId] }
    if (f == null || pu == null || m == null) {
        if (vm.procesandoFoto) Box(Modifier.fillMaxSize()) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
        else LaunchedEffect(Unit) { vm.cerrarFoto() }
        return
    }
    val d = f.deteccion
    val impactos = remember(d) { mutableStateListOf<Impacto>().apply { addAll(d.impactos) } }
    var sel by remember(d) { mutableStateOf<Int?>(null) }
    val (calibres, calibre) = vm.calibresPara(inscripcionId)
    val cerrada = paquete.entradaDe(inscripcionId)?.cerrada == true
    val yaAnotada = (serie * m.porSerie + 1..(serie + 1) * m.porSerie).any { it in pu.disparos }

    Row(Modifier.fillMaxSize().padding(8.dp)) {
        // Foto con los impactos encima
        Box(Modifier.weight(1.7f).fillMaxHeight().background(Color.Black, RoundedCornerShape(8.dp))) {
            FotoConImpactos(f.bitmap, d, impactos, sel,
                onToque = { x, y, radioToque ->
                    val cerca = impactos.withIndex().minByOrNull { hypot(it.value.x - x, it.value.y - y) }
                    if (cerca != null && hypot(cerca.value.x - x, cerca.value.y - y) < radioToque) {
                        sel = cerca.index
                    } else if (!cerrada) {
                        d.impactoEn(x, y)?.let { impactos.add(it); sel = impactos.lastIndex }
                    }
                })
            if (vm.procesandoFoto) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            Text("Toca un impacto para elegirlo, o un punto vacío para añadir uno. Pellizca para ampliar.",
                color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(6.dp))
        }
        Spacer(Modifier.width(10.dp))
        // Panel de la serie
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Text("Puesto ${pu.puesto} · Serie ${serie + 1}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(pu.deportista, fontSize = 17.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in TipoBlanco.entries) {
                    FilterChip(selected = d.tipo == t, onClick = { if (d.tipo != t) vm.reanalizar(t, calibre) },
                        label = { Text(t.nombre) })
                }
            }
            if (calibres.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in calibres) {
                    FilterChip(selected = calibre == c && d.calibreMm == c.mm,
                        onClick = { if (d.calibreMm != c.mm) vm.reanalizar(d.tipo, c) }, label = { Text(c.nombre) })
                }
            }
            for (a in d.avisos) Text(a, color = Color(0xFF9A5B00), fontSize = 15.sp, modifier = Modifier.padding(vertical = 2.dp))
            if (d.elipse == null) Text("Puedes repetir la foto o volver y puntuar con el teclado.", fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))

            val ordenados = impactos.withIndex().sortedWith(
                compareByDescending<IndexedValue<Impacto>> { it.value.valor }.thenByDescending { it.value.interior })
            for (k in 0 until max(m.porSerie, ordenados.size)) {
                val iv = ordenados.getOrNull(k)
                val elegido = iv != null && iv.index == sel
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        .background(if (elegido) Color(0xFFDBE6F5) else Color.White, RoundedCornerShape(6.dp))
                        .clickable(enabled = iv != null) { sel = iv?.index }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${k + 1}.", modifier = Modifier.width(30.dp), color = Color.Gray)
                    if (iv == null) {
                        Text("0  (fuera / sin impacto)", fontSize = 18.sp, color = Color.Gray)
                    } else {
                        val i = iv.value
                        Text("${i.valor}" + if (i.interior && m.tieneInteriores) " ${m.nombreInterior}" else "",
                            fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (i.dudoso) Text("revisar", color = Color(0xFF9A5B00), fontSize = 14.sp)
                        if (i.manual) Text(" a mano", color = AzulF, fontSize = 14.sp)
                    }
                    if (k >= m.porSerie) Text(" sobra", color = RojoF, fontSize = 14.sp)
                }
            }
            val total = ordenados.take(m.porSerie).sumOf { it.value.valor }
            Text("Total serie: $total", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))

            val s = sel
            if (s != null && s in impactos.indices && !cerrada) {
                val i = impactos[s]
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = i.valor > 0, onClick = { impactos[s] = i.copy(valor = i.valor - 1, interior = false, manual = true) },
                        modifier = Modifier.weight(1f)) { Text("−1", fontSize = 18.sp) }
                    OutlinedButton(enabled = i.valor < 10, onClick = { impactos[s] = i.copy(valor = i.valor + 1, manual = true) },
                        modifier = Modifier.weight(1f)) { Text("+1", fontSize = 18.sp) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (m.tieneInteriores) OutlinedButton(enabled = i.valor == 10,
                        onClick = { impactos[s] = i.copy(interior = !i.interior, manual = true) }, modifier = Modifier.weight(1f)) {
                        Text(if (i.interior) "Quitar ${m.nombreInterior}" else "Marcar ${m.nombreInterior}")
                    }
                    OutlinedButton(onClick = { impactos.removeAt(s); sel = null }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RojoF)) { Text("Quitar impacto") }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (!cerrada) {
                if (yaAnotada) Text("Se sustituirá lo que ya hay anotado en esta serie.", color = Color.Gray, fontSize = 14.sp)
                Button(onClick = { vm.aceptarFoto(impactos.toList()) }, enabled = impactos.size <= m.porSerie && !vm.procesandoFoto,
                    modifier = Modifier.fillMaxWidth().height(60.dp), colors = ButtonDefaults.buttonColors(containerColor = VerdeF)) {
                    Text("Aceptar y anotar la serie", fontSize = 18.sp)
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { vm.abrirCamara(inscripcionId, serie) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Repetir la foto")
                }
            } else Text("La entrada está cerrada: solo consulta.", color = Color(0xFF9A5B00))
            TextButton(onClick = { vm.cerrarFoto() }, modifier = Modifier.fillMaxWidth()) {
                Text(if (cerrada) "Volver" else "Volver sin anotar (puntuar con el teclado)")
            }
        }
    }
}

/** Dibuja la foto (recortada al blanco), el ajuste del negro y los impactos; admite zoom y toques. */
@Composable
private fun FotoConImpactos(
    bmp: Bitmap,
    d: es.tiro.puntuacion.vision.Deteccion,
    impactos: List<Impacto>,
    sel: Int?,
    onToque: (x: Double, y: Double, radioToque: Double) -> Unit,
) {
    // Zona a mostrar (en píxeles de la foto): el blanco con algo de margen
    val zona = remember(bmp, d.elipse, d.tipo) {
        val e = d.elipse
        if (e == null) android.graphics.RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        else {
            val r = (d.tipo.radioPuntuableMm + 25) * e.pxPorMm(d.tipo.radioNegroMm)
            android.graphics.RectF(
                max(0.0, e.cx - r).toFloat(), max(0.0, e.cy - r).toFloat(),
                min(bmp.width.toDouble(), e.cx + r).toFloat(), min(bmp.height.toDouble(), e.cy + r).toFloat())
        }
    }
    val imagen = remember(bmp) { bmp.asImageBitmap() }
    var tam by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(bmp) { mutableStateOf(1f) }
    var pan by remember(bmp) { mutableStateOf(Offset.Zero) }
    val pxmm = d.elipse?.pxPorMm(d.tipo.radioNegroMm) ?: 1.0

    fun escala() = if (tam.width == 0) 1f else min(tam.width / zona.width(), tam.height / zona.height()) * zoom
    fun origen(): Offset {
        val s = escala()
        return Offset((tam.width - zona.width() * s) / 2, (tam.height - zona.height() * s) / 2) + pan
    }
    fun aPantalla(x: Double, y: Double): Offset {
        val s = escala(); val o = origen()
        return Offset(o.x + (x.toFloat() - zona.left) * s, o.y + (y.toFloat() - zona.top) * s)
    }

    Canvas(
        Modifier.fillMaxSize()
            .onSizeChanged { tam = it }
            .pointerInput(bmp) {
                detectTransformGestures { _, desplaz, z, _ ->
                    zoom = (zoom * z).coerceIn(1f, 8f)
                    pan = if (zoom == 1f) Offset.Zero else pan + desplaz
                }
            }
            .pointerInput(bmp, d, impactos.size) {
                detectTapGestures { p ->
                    val s = escala(); val o = origen()
                    val x = (p.x - o.x) / s + zona.left
                    val y = (p.y - o.y) / s + zona.top
                    onToque(x.toDouble(), y.toDouble(), max(pxmm * 6, 28.0 / s))
                }
            }
    ) {
        val s = escala(); val o = origen()
        drawImage(imagen,
            srcOffset = IntOffset(zona.left.toInt(), zona.top.toInt()),
            srcSize = IntSize(zona.width().toInt(), zona.height().toInt()),
            dstOffset = IntOffset(o.x.toInt(), o.y.toInt()),
            dstSize = IntSize((zona.width() * s).toInt(), (zona.height() * s).toInt()))
        val e = d.elipse
        if (e != null) {
            // Borde del negro y anillo del 10 tal como los ha medido la app
            val c = aPantalla(e.cx, e.cy)
            for (radioMm in listOf(d.tipo.radioNegroMm, d.tipo.anillos.first().second)) {
                val fa = (e.a * radioMm / d.tipo.radioNegroMm * s).toFloat()
                val fb = (e.b * radioMm / d.tipo.radioNegroMm * s).toFloat()
                withTransform({ translate(c.x, c.y); rotateRad(e.angulo.toFloat(), Offset.Zero) }) {
                    drawOval(Color(0xFF00E5FF), Offset(-fa, -fb), Size(2 * fa, 2 * fb), style = Stroke(1.5.dp.toPx()))
                }
            }
        }
        val radio = (d.calibreMm / 2 * pxmm * s).toFloat().coerceAtLeast(6f)
        impactos.forEachIndexed { i, imp ->
            val p = aPantalla(imp.x, imp.y)
            val color = when {
                i == sel -> Color(0xFF2979FF)
                imp.manual -> Color(0xFF00B0FF)
                imp.dudoso -> AmbarF
                else -> Color(0xFF00E676)
            }
            drawCircle(color, radio + 3.dp.toPx(), p, style = Stroke(if (i == sel) 4.dp.toPx() else 2.5.dp.toPx()))
            drawContext.canvas.nativeCanvas.drawText("${imp.valor}" + if (imp.interior) "*" else "",
                p.x + radio + 6.dp.toPx(), p.y - radio, android.graphics.Paint().apply {
                    this.color = android.graphics.Color.WHITE
                    textSize = 20.sp.toPx()
                    isFakeBoldText = true
                    setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK)
                })
        }
    }
}
