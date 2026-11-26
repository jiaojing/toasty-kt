package toasty.model

/** Generate a database-independent findByX extension for this table column. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class FindBy

/** Generate a database-independent deleteByX extension for this table column. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class DeleteBy
