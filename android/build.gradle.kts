// FCyber Chat - root build file. Applies plugins at version level only (`apply false`); every
// module opts in to what it needs. See PRODUCTION_PLAN.md B.1 for the module layout and reasons.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
