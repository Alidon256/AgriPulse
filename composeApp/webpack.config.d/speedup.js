// Optimize Webpack build speed for Compose Multiplatform Kotlin/JS
// Disables heavy Terser minification and source maps which cause Webpack to hang/take over 30 minutes on large Kotlin IR bundles.
// In production mode config.optimization may not exist yet, so create it before switching minification off.

config.optimization = config.optimization || {};
config.optimization.minimize = false;
config.devtool = false;
