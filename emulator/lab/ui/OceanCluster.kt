package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.*
import android.text.TextUtils
import android.text.TextPaint
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as Ink
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import org.oceanlive.nova.cluster.*
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.nav.NavNotifications
import org.oceanlive.nova.nav.CoastRoute
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

/** AVD-only interpretation of the Ocean owner's manual, pp. 77–81. */
internal object OceanScale {
    fun chargeColor(percent: Int) = when {
        percent <= 10 -> 0xffff4444.toInt()
        percent <= 20 -> 0xffffce32.toInt()
        else -> 0xffffffff.toInt()
    }
    fun gap(power: Float) = 94f - 58f * min(abs(power) / 100f, 1f)
    fun amplitude(kmh: Float) = 9f + 28f * min(kmh / 120f, 1f)
}

@Composable
internal fun OceanCluster(view: ClusterView, options: Int, connected: Boolean) {
    val context = LocalContext.current
    val face = remember(context) { OceanFace(context) }
    val animated = connected && ((view.speed ?: 0) > 0 || view.turnLeft || view.turnRight || options and 3 != 0)
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(animated) {
        while (true) {
            tick = android.os.SystemClock.elapsedRealtime()
            delay(if (animated) 50L else 1000L)
        }
    }
    val route by NavNotifications.labRoutes.collectAsState()
    val guidance = remember(route, view.units) { route?.labSummary(view.units) }
    // Never pair a total remaining distance with a next-turn arrow.
    val nav = view.maneuver.takeIf { guidance == null }
    val sampleNav = options and 8 != 0 && nav == null && guidance == null
    val arrow = nav?.turn ?: Turn.RIGHT.takeIf { sampleNav }
    val road = guidance?.second ?: nav?.street ?: if (sampleNav) "Sample turn" else ""
    val distance = guidance?.first ?: nav?.distance ?: if (sampleNav) (if (view.units == Units.MI) "0.4 mi" else "600 m") else ""
    BoxWithConstraints(Modifier.fillMaxSize().semantics {
        contentDescription = "Ocean simulator, ${view.gear?.letter}, ${view.speed} ${view.units.speed}"
    }) {
        Canvas(Modifier.fillMaxSize()) {
            val c = drawContext.canvas.nativeCanvas
            val saved = c.save()
            c.scale(size.width / 1280f, size.height / 240f)
            c.clipRect(0,0,1280,240)
            face.draw(c, view, tick, options, connected, road, distance, arrow)
            c.restoreToCount(saved)
        }
        if (arrow != null && connected) {
            TurnArrow(arrow, Ink.White, maxWidth * .035f, Modifier.offset(maxWidth * .738f, maxHeight * .35f))
        }
    }
}

private class OceanFace(private val context: Context) {
    private val p = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val neutral = Typeface.create("sans-serif", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val clock = DateFormat.getTimeFormat(context)
    private val date = SimpleDateFormat("EEEE, MMMM d",Locale.getDefault())
    private var minute = -1L
    private var timeText = ""
    private var dayText = ""
    private val oval = RectF()
    private val lamps = mapOf(Telltale.BRAKE_FAULT to 26,Telltale.ABS_FAULT to 27,
        Telltale.AIRBAG to 19,Telltale.SEAT_BELT to 20,Telltale.ESC_FAULT to 39,
        Telltale.STEERING_FAULT to 31,Telltale.POWERTRAIN_FAULT to 15,Telltale.REDUCED_POWER to 11,
        Telltale.LOW_12V to 14,Telltale.LOW_SOC to 13,Telltale.DOOR_OPEN to 18,Telltale.TPMS to 30,
        Telltale.PARK_BRAKE to 24,Telltale.ESC_OFF to 40,Telltale.AEB_FAULT to 35,
        Telltale.HANDS_ON to 32,Telltale.AUTO_HOLD to 43,Telltale.CHARGE_PORT to 12)
    // Text indicators stay legible without shipping any firmware or manual artwork.
    private val legends = mapOf(0 to "POS", 1 to "FOG", 2 to "HI", 4 to "R/F", 5 to "ACC",
        6 to "◀", 7 to "▶", 9 to "LKA", 11 to "PWR", 12 to "PLUG", 13 to "SOC", 14 to "12V",
        15 to "HV", 18 to "DOOR", 19 to "SRS", 20 to "BELT", 21 to "REAR", 24 to "(P)",
        26 to "(!)", 27 to "ABS", 30 to "TPMS", 31 to "EPS", 32 to "HOLD", 35 to "AEB",
        39 to "ESC", 40 to "OFF", 43 to "AUTO")
    private fun Canvas.glyph(id:Int,x:Float,y:Float,w:Float) {
        val color = when(id) {
            6,7,0 -> 0xff54de6b.toInt()
            2,5,9 -> 0xff42bcff.toInt()
            14,15,19,20,24,26 -> 0xffff5757.toInt()
            else -> 0xffffc54b.toInt()
        }
        label(legends[id] ?: return,x,y+5f,if(id==6 || id==7) 32f else 13f,color=color,font=bold,width=w)
    }
    private fun Canvas.label(t:String,x:Float,y:Float,size:Float,align:Paint.Align=Paint.Align.CENTER,
                             color:Int=Color.WHITE,font:Typeface=neutral,width:Float=1280f) {
        p.style=Paint.Style.FILL;p.color=color;p.typeface=font;p.textAlign=align;p.textSize=size
        val text=if(p.measureText(t)>width) TextUtils.ellipsize(t,p,width,TextUtils.TruncateAt.END).toString() else t
        drawText(text,x,y,p)
    }
    private fun Canvas.pill(t:String,bg:Int){
        p.style=Paint.Style.FILL;p.color=bg
        drawRoundRect(414f,5f,866f,51f,23f,23f,p)
        label(t,640f,36f,23f,font=bold,width=420f)
    }
    private val background=RadialGradient(640f,150f,400f,intArrayOf(0xff020304.toInt(),0x00ffffff,0xff000000.toInt()),floatArrayOf(0f,.48f,1f),Shader.TileMode.CLAMP)
    private fun Canvas.waves(v:ClusterView,ms:Long) {
        val speed=v.speed?:return
        val power=v.driveKw?.toFloat()?:return
        if(speed<=0 || abs(power)<.3f || v.charging) return
        val kmh=speed * (if(v.units==Units.MI) 1.609344f else 1f)
        val gap=OceanScale.gap(power)
        val phase=(ms%2200)/2200f * if(power<0) -1 else 1
        val color=if(power<0) 0xff29c9ff.toInt() else 0xffff980a.toInt()
        val height=OceanScale.amplitude(kmh)
        val sc=save()
        clipRect(232f,0f,1048f,192f)
        p.style=Paint.Style.STROKE;p.color=color
        for(i in 0..13){
            val radius=(i+phase)*gap
            if(radius !in 5f..395f)continue
            val opacity=sin(Math.PI*radius/395.0).toFloat()
            oval.set(640f-radius,150f-radius*height/100f,640f+radius,150f+radius*height/100f)
            for(j in 1..4){
                p.strokeWidth=gap*.08f*j*j
                p.alpha=(opacity*(if(j==1) 105 else 34/j)).toInt()
                drawOval(oval,p)
            }
        }
        p.style=Paint.Style.FILL;p.alpha=255;p.shader=background
        drawRect(232f,0f,1048f,192f,p);p.shader=null
        restoreToCount(sc)
    }
    fun draw(c:Canvas,v:ClusterView,ms:Long,o:Int,connected:Boolean,road:String,distance:String,arrow:Turn?)=with(c){
        drawColor(Color.BLACK)
        val test=o and 4!=0
        val soc=v.socPct?.roundToInt()?.coerceIn(0,100)
        val left=Paint.Align.LEFT; val right=Paint.Align.RIGHT
        val blue=0xff14b7ff.toInt()
        if(!connected){pill("Waiting for vehicle data",0xff344151.toInt());label("—",640f,150f,105f);return@with}
        waves(v,ms)
        val moving=v.gear==Gear.D||v.gear==Gear.R
        val drive=when(v.driveMode ?: (o shr 5 and 3)){1->"FUN";2->"HYPER";else->"EARTH"}
        val now=System.currentTimeMillis()
        if(now/60000!=minute){
            minute=now/60000
            timeText=clock.format(Date(now));dayText=date.format(Date(now))
        }
        val signal=test||ms%900<480
        if(signal && (test||v.turnLeft||o and 1!=0))glyph(6,491f,120f,40f)
        if(signal && (test||v.turnRight||o and 2!=0))glyph(7,789f,120f,40f)
        if(test||o and 16!=0) {glyph(0,32f,92f,38f);glyph(1,74f,92f,38f)}
        if(test||Telltale.HIGH_BEAM in v.lights)glyph(2,116f,92f,38f)
        if(test||Telltale.REAR_FOG in v.lights)glyph(4,158f,92f,38f)
        label(v.rangeKm?.let{v.units.distance(it).roundToInt().toString()}?:"—",239f,107f,36f,right,font=bold,width=74f)
        label(v.units.distance,242f,107f,20f,left)
        p.color=Color.WHITE;p.strokeWidth=2f
        drawLine(15f,121f,270f,121f,p);drawLine(1010f,121f,1264f,121f,p)
        drawRoundRect(15f,134f,111f,154f,2f,2f,p)
        label(drive,63f,150f,17f,color=Color.BLACK,font=bold)
        p.color=0xff34383d.toInt();drawRoundRect(121f,134f,218f,154f,2f,2f,p)
        if(soc!=null){
            p.color=OceanScale.chargeColor(soc)
            drawRoundRect(121f,134f,121f+.97f*soc,154f,2f,2f,p)
        }
        label(soc?.let{"$it%"}?:"—",272f,152f,20f,right,font=bold)
        label(v.gear?.letter?:"–",323f,142f,62f)
        if(test||v.cruise!=null||o and 128!=0){
            glyph(5,411f,116f,54f)
            label((v.cruise?.setSpeed?:if(v.units==Units.MI)65 else 105).toString(),411f,151f,30f,color=blue)
        }
        if(test||o and 128!=0||Telltale.LANE_KEEP in v.lights)glyph(9,876f,119f,48f)
        label(v.speed?.toString()?:"—",640f,161f,139f,font=light,width=235f)
        label(v.units.speed.uppercase(Locale.ROOT),640f,189f,20f,font=bold)
        label(distance.ifBlank{timeText},1010f,106f,34f,left,font=bold,width=254f)
        label(road.ifBlank{dayText},1010f,151f,21f,left,width=254f)
        val warning=v.lights.firstOrNull{it.words!=null && it!=Telltale.PARK_BRAKE && it!=Telltale.CHARGE_PORT}
        when{
            test->pill("Indicator check",0xff007dc6.toInt())
            warning!=null->pill(warning.words.orEmpty(),if(warning.color==TelltaleColor.RED)0xffb41d23.toInt() else 0xff9c5b00.toInt())
            soc!=null && soc<20 ->pill("Low battery",0xff9c5b00.toInt())
            v.charging ->pill("Charging",0xff007dc6.toInt())
            v.gear==Gear.P->pill("Press brake pedal to shift gear",0xff007dc6.toInt())
        }
        if(v.ready && !v.charging || test)label("READY",640f,229f,23f,color=0xff53df53.toInt(),font=bold)
        val lit=if(test) legends.keys.filter { it >= 10 } else buildList {
            for(t in v.lights) lamps[t]?.let{add(it)}
            if(v.charging)add(12)
            if(soc!=null && soc<20)add(13)
            if(o and 256!=0)add(20)
            if(moving && o and 256!=0)add(21)
        }.distinct()
        val first=minOf(15,(lit.size+1)/2)
        lit.forEachIndexed{i,id->
            val x=if(i<first) 568f-(first-1-i)*38f else 712f+(i-first)*38f
            glyph(id,x,219f,37f)
        }
    }
}

// CoastPlay v1 provides route totals only. Keep the current road separate from turn instructions.
internal fun CoastRoute.labSummary(units: Units): Pair<String,String> {
    if (recalculating) return "Rerouting" to "CoastPlay"
    val remaining = remainingMeters?.let { meters ->
        val value = meters / (if (units == Units.MI) 1609.344 else 1000.0)
        String.format(Locale.US, if (value < 100) "%.1f %s" else "%.0f %s", value, units.distance)
    }
    val time = remainingSeconds?.let { "${it / 60 + if (it % 60 > 0) 1 else 0} min" }
    val target = if (stop) "to stop" else "left"
    val top = (remaining ?: time)?.let { "$it $target" } ?: "CoastPlay"
    return top to (currentRoad ?: destination ?: if (remaining != null) time ?: "CoastPlay" else "CoastPlay")
}
