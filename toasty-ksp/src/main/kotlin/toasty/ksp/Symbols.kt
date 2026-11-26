package toasty.ksp

import com.google.devtools.ksp.symbol.*

internal class CodegenProblem(val node: KSNode, message: String) : RuntimeException(message)
internal class DeferredSymbols : RuntimeException()
internal fun KSType.underlying(onAlias: (KSTypeAlias) -> Unit = {}): KSType {
    val alias = declaration as? KSTypeAlias ?: return this
    onAlias(alias)
    val inner = alias.type.resolve().underlying(onAlias)
    return if (nullability == Nullability.NULLABLE) inner.makeNullable() else inner
}
internal fun KSAnnotated.annotation(name: String): KSAnnotation? = annotations.find {
    it.annotationType.resolve().declaration.qualifiedName?.asString() == "toasty.model.$name"
}
