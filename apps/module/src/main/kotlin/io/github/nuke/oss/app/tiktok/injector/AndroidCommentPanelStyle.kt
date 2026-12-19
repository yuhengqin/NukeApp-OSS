package io.github.nuke.oss.app.tiktok.injector

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.TextView
import io.github.nuke.oss.app.tiktok.feature.comment.CommentPanelStyle
import java.io.File
import java.lang.ref.WeakReference
import java.util.WeakHashMap

// Only the verified page owns the binding. Its root may cover the entire Activity, while
// the panel surface inside CommentNestedLayout covers just the comments.
internal class AndroidCommentPanelStyle : CommentPanelStyle {
    private var cached: Pair<String, Bitmap>? = null
    private val bindings = WeakHashMap<View, WeakReference<Binding>>()
    @Volatile private var closed = false

    override fun apply(page: Any, transparent: Boolean, textColor: Int?, background: File?) {
        val root = page as? View ?: return
        if (closed) return
        release(root)
        val image = background?.let { decode(it, root) }
        if (!transparent && textColor == null && image == null) return
        val binding = Binding(root, transparent, textColor, image)
        bindings[root] = WeakReference(binding)
        root.addOnAttachStateChangeListener(binding)
        if (root.isAttachedToWindow) binding.onViewAttachedToWindow(root)
    }

    override fun release(page: Any) {
        if (page is View) bindings.remove(page)?.get()?.close()
    }

    override fun close() {
        closed = true
        Handler(Looper.getMainLooper()).post {
            bindings.values.toList().forEach { it.get()?.close() }
            bindings.clear()
            cached = null
        }
    }

    private class Colors(val text: ColorStateList, val hint: ColorStateList?)

    private class Binding(
        val root: View,
        val transparent: Boolean,
        val color: Int?,
        image: Bitmap?,
    ) : View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnScrollChangedListener {
        private val cover = image?.let(::CoverDrawable)
        private val colors = WeakHashMap<TextView, Colors>()
        private var surface: View? = null
        private var original: Drawable? = null

        override fun onViewAttachedToWindow(view: View) {
            if (view !== root) return
            view.viewTreeObserver.addOnGlobalLayoutListener(this)
            view.viewTreeObserver.addOnScrollChangedListener(this)
            onGlobalLayout()
        }

        override fun onViewDetachedFromWindow(view: View) {
            if (view !== root) {
                if (view is TextView) restoreText(view)
                return
            }
            view.viewTreeObserver.removeOnGlobalLayoutListener(this)
            view.viewTreeObserver.removeOnScrollChangedListener(this)
            restore()
        }

        fun close() {
            root.removeOnAttachStateChangeListener(this)
            onViewDetachedFromWindow(root)
        }

        override fun onScrollChanged() {
            if (color != null) onGlobalLayout()
        }

        override fun onGlobalLayout() {
            val panel = if (root.isShown) find(root, "CommentNestedLayout") as? ViewGroup else null
            val list = panel?.let { find(it, "CommentRecyclerView") }
            val target = if (list != null) generateSequence(list) { it.parent as? View }.firstOrNull { it.parent === panel } else null
            if (surface !== target || target?.isShown != true) restore()
            if (target == null || !target.isShown) return
            surface = target
            if ((transparent || cover != null) && target.background !== cover) {
                original = target.background
                target.background = cover
            }
            if (color != null) restyle(target, color)
        }

        private fun find(view: View, name: String): View? {
            if (view.javaClass.simpleName == name) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), name)?.let { return it }
            return null
        }

        private fun restyle(view: View, color: Int) {
            if (view is TextView) {
                val field = view as? EditText
                val previous = colors[view]
                if (previous == null) view.addOnAttachStateChangeListener(this)
                if (previous == null || view.currentTextColor != color || field != null && field.currentHintTextColor != color) {
                    colors[view] = Colors(
                        if (previous != null && view.currentTextColor == color) previous.text else view.textColors,
                        if (previous != null && field?.currentHintTextColor == color) previous.hint else field?.hintTextColors,
                    )
                    if (view.currentTextColor != color) view.setTextColor(color)
                    if (field != null && field.currentHintTextColor != color) field.setHintTextColor(color)
                }
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) restyle(view.getChildAt(i), color)
        }

        private fun restoreText(view: TextView) {
            val saved = colors.remove(view) ?: return
            view.removeOnAttachStateChangeListener(this)
            if (view.currentTextColor == color) view.setTextColor(saved.text)
            if (view is EditText && view.currentHintTextColor == color) view.setHintTextColor(saved.hint)
        }

        private fun restore() {
            colors.keys.toList().forEach(::restoreText)
            surface?.let { if ((transparent || cover != null) && it.background === cover) it.background = original }
            surface = null
            original = null
        }
    }

    // Decoded at most at the screen's size, so a large photo does not hold a full-size bitmap.
    private fun decode(file: File, view: View): Bitmap? {
        val key = "${file.path}:${file.length()}:${file.lastModified()}"
        cached?.takeIf { it.first == key }?.let { return it.second }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val metrics = view.resources.displayMetrics
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= metrics.widthPixels && bounds.outHeight / (sample * 2) >= metrics.heightPixels) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        cached = key to bitmap
        return bitmap
    }

    // Scales the image to cover the bounds and centres it, cropping what does not fit.
    private class CoverDrawable(val bitmap: Bitmap) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val matrix = Matrix()

        override fun draw(canvas: Canvas) {
            val area = bounds
            if (area.isEmpty) return
            val scale = maxOf(area.width().toFloat() / bitmap.width, area.height().toFloat() / bitmap.height)
            matrix.setScale(scale, scale)
            matrix.postTranslate(area.left + (area.width() - bitmap.width * scale) / 2, area.top + (area.height() - bitmap.height * scale) / 2)
            canvas.save()
            canvas.clipRect(area)
            canvas.drawBitmap(bitmap, matrix, paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
