package com.autodiag.pro.cockpit

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.autodiag.pro.cockpit.ThemeTokens as T
import kotlin.math.min

@Composable
fun CockpitScreen(vm: CockpitViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(colorScheme = darkColorScheme(
            background = T.Background, surface = T.Surface, primary = T.Cyan,
            onBackground = T.Text, onSurface = T.Text, error = T.Red
        )) {
            BoxWithConstraints(Modifier.fillMaxSize().background(T.Background)) {
                val wide = maxWidth >= 850.dp || maxWidth > maxHeight
                Column(Modifier.fillMaxSize().padding(horizontal = if (wide) 20.dp else 12.dp, vertical = 10.dp)) {
                    TopTelemetryBar(state, onConnect = vm::connectDemo)
                    Spacer(Modifier.height(12.dp))
                    if (wide) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1.05f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("لوحة العدادات", color = T.Muted, fontSize = 12.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ArcClusterGauge("سرعة", state.sample.speed.toFloat(), 220f, "km/h", Modifier.weight(1f), T.Cyan)
                                    ArcClusterGauge("RPM", state.sample.rpm.toFloat(), 7000f, "rpm", Modifier.weight(1f), T.Green)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ArcClusterGauge("حرارة", state.sample.coolantC.toFloat(), 130f, "°C", Modifier.weight(1f), if (state.sample.coolantC > 105) T.Red else T.Amber)
                                    ArcClusterGauge("فولت", state.sample.voltage.toFloat(), 16f, "V", Modifier.weight(1f), T.Cyan)
                                }
                            }
                            Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                VehicleBlueprintCanvas(state, vm::selectSystem, Modifier.weight(1f).fillMaxWidth())
                                DriveModeSwitcher(state.mode, vm::setMode)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ReadoutPanel(state)
                                AlertPanel(state)
                                Button(onClick = vm::toggleRisk, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (state.riskMode) "إظهار الحالة السليمة" else "محاكاة حالة خطر")
                                }
                            }
                        }
                    } else {
                        DriveModeSwitcher(state.mode, vm::setMode)
                        Spacer(Modifier.height(8.dp))
                        when (state.mode) {
                            DriveMode.Check -> {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ArcClusterGauge("RPM", state.sample.rpm.toFloat(), 7000f, "rpm", Modifier.weight(1f), T.Cyan)
                                    ArcClusterGauge("السرعة", state.sample.speed.toFloat(), 220f, "km/h", Modifier.weight(1f), T.Green)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ArcClusterGauge("حرارة", state.sample.coolantC.toFloat(), 130f, "°C", Modifier.weight(1f), T.Amber)
                                    ArcClusterGauge("البطارية", state.sample.voltage.toFloat(), 16f, "V", Modifier.weight(1f), T.Cyan)
                                }
                                VehicleBlueprintCanvas(state, vm::selectSystem, Modifier.weight(1f).fillMaxWidth())
                            }
                            DriveMode.Telemetry -> {
                                ReadoutPanel(state)
                                TelemetryBars(state)
                                Spacer(Modifier.weight(1f))
                            }
                            DriveMode.Tech -> {
                                ReadoutPanel(state)
                                AlertPanel(state)
                                Spacer(Modifier.weight(1f))
                            }
                        }
                        AlertPanel(state)
                        Button(onClick = vm::toggleRisk, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.riskMode) "إظهار الحالة السليمة" else "محاكاة حالة خطر")
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("وضع المحاكاة — لا توجد قراءة فعلية من ECU", color = T.Amber, fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun TopTelemetryBar(s: CockpitUiState, onConnect: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(T.Surface, RoundedCornerShape(14.dp)).border(1.dp, T.Border, RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("AUTODIAG PRO", color = T.Text, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text(if (s.connected) "ELM327 • تجريبي متصل" else "ELM327 • غير متصل", color = if (s.connected) T.Green else T.Amber, fontSize = 11.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(s.protocol, color = T.Muted, fontSize = 9.sp)
            Text("${s.sample.voltage} V  •  ${s.sample.latencyMs} ms", color = T.Cyan, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onConnect, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) { Text(if (s.connected) "فصل" else "محاكاة", fontSize = 11.sp) }
    }
}

@Composable
private fun ArcClusterGauge(label: String, value: Float, max: Float, unit: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color) {
    val target = (value / max).coerceIn(0f, 1f)
    val animated by animateFloatAsState(target, label = "gauge-$label")
    var peak by remember(label) { mutableFloatStateOf(0f) }
    LaunchedEffect(target) { if (target > peak) peak = target }
    Column(modifier.background(T.Surface, RoundedCornerShape(16.dp)).border(1.dp, T.Border, RoundedCornerShape(16.dp)).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = T.Muted, fontSize = 11.sp)
        Box(Modifier.fillMaxWidth().aspectRatio(1.35f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().drawWithCache {
                onDrawBehind {
                    val stroke = min(size.width, size.height) * .105f
                    val diameter = min(size.width * .86f, size.height * 1.65f)
                    val left = (size.width - diameter) / 2f
                    val top = size.height * .12f
                    val rect = androidx.compose.ui.geometry.Rect(left, top, left + diameter, top + diameter)
                    drawArc(T.Border, 135f, 270f, false, rect.topLeft, rect.size, style = Stroke(stroke, cap = StrokeCap.Round))
                    drawArc(color, 135f, 270f * animated, false, rect.topLeft, rect.size, style = Stroke(stroke, cap = StrokeCap.Round))
                    val a = Math.toRadians((135 + 270 * peak).toDouble())
                    val cx = rect.center.x + kotlin.math.cos(a).toFloat() * diameter / 2f
                    val cy = rect.center.y + kotlin.math.sin(a).toFloat() * diameter / 2f
                    drawCircle(T.Amber, stroke * .28f, androidx.compose.ui.geometry.Offset(cx, cy))
                }
            }) {}
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (unit == "V") "%.1f".format(value) else value.toInt().toString(), color = T.Text, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                Text(unit, color = T.Muted, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun VehicleBlueprintCanvas(s: CockpitUiState, onSelect: (String?) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.background(T.Surface, RoundedCornerShape(16.dp)).border(1.dp, T.Border, RoundedCornerShape(16.dp)).padding(10.dp)) {
        Text("مخطط أنظمة المركبة", color = T.Text, fontWeight = FontWeight.Medium, fontSize = 13.sp)
        Text("اختر نقطة لعرض أعطال النظام", color = T.Muted, fontSize = 10.sp)
        Box(Modifier.fillMaxWidth().weight(1f).padding(4.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val w=size.width; val h=size.height
                val body = androidx.compose.ui.geometry.RoundRect( androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(w*.20f,h*.12f,w*.80f,h*.88f), androidx.compose.ui.geometry.CornerRadius(w*.20f)))
                drawRoundRect(T.Border, androidx.compose.ui.geometry.Offset(w*.22f,h*.08f), androidx.compose.ui.geometry.Size(w*.56f,h*.84f), androidx.compose.ui.geometry.CornerRadius(w*.22f), style=Stroke(2.dp.toPx()))
                drawRoundRect(T.Border, androidx.compose.ui.geometry.Offset(w*.30f,h*.20f), androidx.compose.ui.geometry.Size(w*.40f,h*.22f), androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()), style=Stroke(1.5.dp.toPx()))
                drawRoundRect(T.Border, androidx.compose.ui.geometry.Offset(w*.30f,h*.58f), androidx.compose.ui.geometry.Size(w*.40f,h*.18f), androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()), style=Stroke(1.5.dp.toPx()))
                listOf(.32f to .30f, .68f to .30f, .32f to .68f, .68f to .68f).forEachIndexed { i,p ->
                    val active = s.riskMode && (i==0 || i==2)
                    drawCircle(if(active) T.Red else T.Cyan, 7.dp.toPx(), androidx.compose.ui.geometry.Offset(w*p.first,h*p.second))
                }
            }
            val spots = listOf("المحرك" to (.32f to .30f), "البطارية" to (.68f to .30f), "التبريد" to (.32f to .68f), "العادم" to (.68f to .68f))
            spots.forEach { (name, p) ->
                Box(Modifier.fillMaxSize().wrapContentSize(Alignment.TopStart).offset(x=(p.first*260).dp,y=(p.second*210).dp).clickable { onSelect(if(s.selectedSystem==name) null else name) }.background(if(s.selectedSystem==name) T.Cyan.copy(.2f) else T.Background.copy(.65f), CircleShape).padding(horizontal=6.dp, vertical=3.dp)) {
                    Text(name, color=if(s.selectedSystem==name) T.Cyan else T.Text, fontSize=9.sp)
                }
            }
        }
    }
}

@Composable
private fun DriveModeSwitcher(mode: DriveMode, onChange: (DriveMode) -> Unit) {
    Row(Modifier.fillMaxWidth().background(T.Surface, CircleShape).padding(4.dp), horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        listOf(DriveMode.Check to "فحص", DriveMode.Telemetry to "بيانات حية", DriveMode.Tech to "فني").forEach { (m,label) ->
            val selected = mode==m
            Box(Modifier.weight(1f).background(if(selected) T.Cyan.copy(.16f) else T.Surface, CircleShape).clickable { onChange(m) }.padding(vertical=10.dp), contentAlignment=Alignment.Center) {
                Text(label, color=if(selected) T.Cyan else T.Muted, fontSize=11.sp)
            }
        }
    }
}

@Composable
private fun ReadoutPanel(s: CockpitUiState) {
    Column(Modifier.fillMaxWidth().background(T.Surface, RoundedCornerShape(14.dp)).border(1.dp,T.Border,RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Text("القراءات المباشرة", color=T.Text, fontWeight=FontWeight.SemiBold, fontSize=13.sp)
        MetricLine("حرارة سائل التبريد", "${s.sample.coolantC} °C", s.sample.coolantC>105)
        MetricLine("جهد النظام", "${"%.1f".format(s.sample.voltage)} V", s.sample.voltage<12.2)
        MetricLine("Fuel Trim", "${"%.1f".format(s.sample.fuelTrim)} %", s.sample.fuelTrim>15)
        MetricLine("Throttle", "${s.sample.throttle} %", false)
    }
}
@Composable private fun MetricLine(label:String,value:String,warn:Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) {
        Text(label,color=T.Muted,fontSize=11.sp)
        Text(value,color=if(warn) T.Red else T.Text,fontSize=12.sp,fontWeight=FontWeight.Medium, fontFeatureSettings="tnum")
    }
}
@Composable private fun AlertPanel(s: CockpitUiState) {
    Column(Modifier.fillMaxWidth().background(T.Surface,RoundedCornerShape(14.dp)).border(1.dp,T.Border,RoundedCornerShape(14.dp)).padding(10.dp)) {
        Text("الأعطال النشطة • ${s.alerts.size}",color=T.Text,fontSize=12.sp,fontWeight=FontWeight.SemiBold)
        if(s.alerts.isEmpty()) Text("لا توجد أعطال في المحاكاة الحالية",color=T.Green,fontSize=10.sp)
        s.alerts.filter { s.selectedSystem==null || (s.selectedSystem=="المحرك" && it.code=="P0300") || (s.selectedSystem=="التبريد" && false) }.forEach { alert ->
            Column(Modifier.fillMaxWidth().padding(top=6.dp).border(1.dp,if(alert.critical) T.Red.copy(.5f) else T.Amber.copy(.5f),RoundedCornerShape(9.dp)).padding(8.dp)) {
                Text(alert.code,color=if(alert.critical) T.Red else T.Amber,fontWeight=FontWeight.Bold,fontFeatureSettings="tnum")
                Text(alert.title,color=T.Text,fontSize=11.sp)
                Text(alert.detail,color=T.Muted,fontSize=9.sp)
                Text("معاينة Freeze Frame (تجريبية)",color=T.Cyan,fontSize=9.sp)
            }
        }
    }
}
@Composable private fun TelemetryBars(s:CockpitUiState) {
    Column(Modifier.fillMaxWidth().padding(top=10.dp)) {
        Text("مؤشرات المحرك",color=T.Text,fontSize=12.sp)
        listOf("RPM" to s.sample.rpm/7000f,"Speed" to s.sample.speed/220f,"Throttle" to s.sample.throttle/100f).forEach { (name,v) ->
            Text(name,color=T.Muted,fontSize=10.sp)
            LinearProgressIndicator(progress={v.coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(7.dp),color=T.Cyan,trackColor=T.Border)
        }
    }
}
