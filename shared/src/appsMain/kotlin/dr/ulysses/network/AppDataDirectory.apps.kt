package dr.ulysses.network

/**
 * Where this device keeps files that must survive restarts, like the server certificate.
 */
internal expect fun appDataDirectory(): String
