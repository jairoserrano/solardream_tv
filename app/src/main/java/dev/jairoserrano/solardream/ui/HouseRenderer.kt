package dev.jairoserrano.solardream.ui

import android.graphics.*

/** Perspectiva axonométrica. La luz y la cubierta se actualizan solo al grabar la escena. */
internal class HouseRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val glass = LinearGradient(750f,340f,815f,411f,0xFF4187AD.toInt(),0xFF14354F.toInt(),Shader.TileMode.CLAMP)
    private val light = RadialGradient(776f,453f,78f,0x50FFBA61,0x00FFB358,Shader.TileMode.CLAMP)
    fun draw(c: Canvas, alpha: Int, night: Boolean, intensity: Float) {
        fun face(color: Long, vararg v: Float, shader: Shader? = null) {
            shape.rewind()
            shape.moveTo(v[0],v[1])
            for (i in 2 until v.size step 2) shape.lineTo(v[i],v[i+1])
            shape.close()
            paint.style = Paint.Style.FILL
            paint.color = color.toInt()
            paint.alpha = alpha
            paint.shader = shader
            c.drawPath(shape,paint)
            paint.shader = null
        }
        fun edge(x: Float, y: Float, u: Float, v: Float, color: Long, weight: Float = 1f) {
            paint.color = color.toInt()
            paint.strokeWidth = weight
            paint.alpha = alpha
            c.drawLine(x,y,u,v,paint)
        }
        face(0xFF0A1622,673f,474f,793f,415f,934f,468f,807f,537f)
        face(0xFF26475B,678f,462f,796f,408f,922f,462f,806f,519f)
        face(0xFF152F42,678f,462f,806f,519f,806f,530f,678f,473f)
        face(0xFF0D2439,806f,519f,922f,462f,922f,473f,806f,530f)
        edge(678f,462f,806f,519f,0xFF6BA2B4)
        edge(806f,519f,922f,462f,0xFF47748C)
        face(0xFF406980,706f,393f,806f,437f,806f,503f,706f,459f)
        face(0xFF1B4158,806f,437f,848f,360f,892f,397f,892f,460f,806f,503f)
        face(0xFF092135,694f,394f,805f,444f,853f,361f,901f,401f,901f,391f,851f,343f,694f,384f)
        face(0xFF32749B,694f,384f,743f,304f,851f,343f,805f,434f,shader=glass)
        face(0xFF23607C,851f,343f,901f,391f,891f,395f,851f,356f)
        edge(694f,384f,805f,434f,0xFFA4E2F5,2.3f)
        edge(805f,434f,851f,343f,0xFFA4E2F5,2.3f)
        edge(743f,304f,851f,343f,0xFFA4E2F5,1.8f)
        edge(694f,384f,743f,304f,0xFF80BED3,1.5f)
        // Dos hileras de módulos sobre la pendiente iluminada.
        face(0xFF102D48,711f,380f,747f,317f,836f,350f,801f,419f)
        val glint = Color.rgb(70+(140*intensity).toInt(),150+(80*intensity).toInt(),214).toLong()
        for (i in 0..5) {
            val f = i/5f
            edge(711+90*f,380+39*f,747+89*f,317+33*f,glint,1.4f)
        }
        for (i in 0..3) {
            val f = i/3f
            edge(711+36*f,380-63*f,801+35*f,419-69*f,glint,1.4f)
        }
        val window = if (night) 0xFFFFCE80 else 0xFF8ADBF2
        for (x in listOf(717f,744f,771f)) {
            val y = 409f+(x-717)*.44f
            face(window,x,y,x+20,y+9,x+20,y+40,x,y+31)
            edge(x+10,y+4,x+10,y+36,0xFF284658,2f)
        }
        face(0xFF0C2134,821f,448f,845f,436f,845f,483f,821f,495f)
        face(window,855f,422f,879f,410f,879f,441f,855f,453f)
        edge(867f,416f,867f,447f,0xFF254555,2f)
        if (night) {
            paint.shader = light
            c.drawCircle(776f,453f,78f,paint)
            paint.shader = null
        }
    }
}
