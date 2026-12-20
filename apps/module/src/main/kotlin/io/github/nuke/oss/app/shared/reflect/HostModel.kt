package io.github.nuke.oss.app.shared.reflect

import io.github.nuke.oss.hook.api.BeforeCall
import io.github.nuke.oss.hook.api.HookSpec
import java.lang.reflect.Field
import java.lang.reflect.Modifier

// Only use on plain host data holders. Do not invoke arbitrary constructors with guessed defaults.
// The caller replaces each mutable child it edits before exposing the copy to the host.
private val copies = object : ClassCache<(Any) -> Any>() {
    override fun computeValue(type: Class<*>): (Any) -> Any {
        val fields = generateSequence(type) { it.superclass }.takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }.filterNot { Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }.toList()
        val constructors = type.declaredConstructors.filterNot { it.isSynthetic }
        val constructor = constructors.singleOrNull { it.parameterCount == 0 }
            ?: constructors.singleOrNull { ctor ->
                ctor.parameterTypes.toList() == fields.map { it.type } ||
                    (ctor.parameterCount == fields.size && ctor.parameterTypes.distinct().size == fields.size &&
                        ctor.parameterTypes.all { parameter -> fields.count { it.type == parameter } == 1 })
            } ?: error("No unambiguous model constructor for ${type.name}")
        constructor.isAccessible = true
        val arguments = if (constructor.parameterTypes.toList() == fields.map { it.type }) fields
            else constructor.parameterTypes.map { parameter -> fields.single { it.type == parameter } }
        return { source ->
            val copy = constructor.newInstance(*arguments.map { it.get(source) }.toTypedArray())
            for (field in fields) field.set(copy, field.get(source))
            copy
        }
    }
}

internal fun copyHostModel(source: Any): Any = copies.get(source.javaClass)(source)

// Some bindings read a field through their receiver or require the original model identity.
// Keep a slot even for skipped or failed entries, and never retain the call frame.
internal class FieldOverride(val owner: Any, val field: Field, val value: Any) {
    private val original = field.get(owner)

    fun restore() {
        val current = field.get(owner)
        if (current === value || (field.type.isPrimitive && current == value)) field.set(owner, original)
    }
}

internal fun temporaryField(id: String, select: (BeforeCall) -> FieldOverride?): HookSpec {
    val calls = ThreadLocal<ArrayDeque<FieldOverride?>>()
    return HookSpec(id, before = { call ->
        val stack = calls.get() ?: ArrayDeque<FieldOverride?>().also(calls::set)
        stack.addLast(null)
        val change = select(call) ?: return@HookSpec
        change.field.set(change.owner, change.value)
        stack[stack.lastIndex] = change
    }, after = {
        val stack = checkNotNull(calls.get())
        val change = stack.removeLast()
        if (stack.isEmpty()) calls.remove()
        change?.restore()
    })
}
