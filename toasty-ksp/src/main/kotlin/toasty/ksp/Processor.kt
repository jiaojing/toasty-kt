package toasty.ksp

import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*
import com.squareup.kotlinpoet.ksp.writeTo

class ToastyProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor = ToastyProcessor(environment)
}

private class ToastyProcessor(private val environment: SymbolProcessorEnvironment) : SymbolProcessor {
    private val generated = mutableSetOf<String>()
    private val claimedFiles = mutableSetOf<String>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val deferred = mutableListOf<KSAnnotated>()
        val columns = (resolver.getSymbolsWithAnnotation("toasty.model.FindBy") +
            resolver.getSymbolsWithAnnotation("toasty.model.DeleteBy")).toList()
            .distinctBy { (it as? KSPropertyDeclaration)?.qualifiedName?.asString() ?: it }
        val tableOwners = linkedMapOf<KSClassDeclaration, MutableList<KSPropertyDeclaration>>()
        columns.forEach { symbol ->
            val property = symbol as? KSPropertyDeclaration
            val owner = property?.parentDeclaration as? KSClassDeclaration
            if (owner == null) environment.logger.error("Toasty: @FindBy/@DeleteBy requires a table column", symbol)
            else tableOwners.getOrPut(owner) { mutableListOf() } += property
        }
        tableOwners.forEach { (owner, columns) ->
            val id = owner.qualifiedName?.asString() ?: return@forEach
            if ("table:$id" in generated) return@forEach
            try {
                val definition = parseHelpers(owner, columns)
                definition.fields.forEach { field ->
                    field.functions.forEach { name ->
                        resolver.getFunctionDeclarationsByName(resolver.getKSNameFromString(
                            if (definition.table.packageName.isEmpty()) name else definition.table.packageName + "." + name), true)
                            .filter { it.extensionReceiver?.resolve()?.declaration?.qualifiedName == owner.qualifiedName }
                            .firstOrNull()?.let { throw CodegenProblem(it, "Generated helper name collides with another extension") }
                    }
                }
                val file = definition.table.packageName + "." + definition.fileName
                if (file in claimedFiles) throw CodegenProblem(owner, "Generated helper file name collides")
                emitHelpers(definition).writeTo(environment.codeGenerator, aggregating = false)
                claimedFiles += file
                generated += "table:$id"
            } catch (_: DeferredSymbols) { deferred += columns
            } catch (problem: CodegenProblem) { environment.logger.error("Toasty: ${problem.message}", problem.node) }
        }
        return deferred
    }
}
