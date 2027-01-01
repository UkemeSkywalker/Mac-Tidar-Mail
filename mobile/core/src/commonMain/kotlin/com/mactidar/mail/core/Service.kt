package com.mactidar.mail.core

/** Public addresses of the live service, the same ones the web app ships (.env.production). Not secrets. */
object Service {
    /** Also set in the Android and iPhone projects. */
    const val VERSION = "1.0"
    const val API = "https://t3ygt1gqh2.execute-api.af-south-1.amazonaws.com"
    const val WEB = "https://mail.mactidar.com"
    const val REGION = "af-south-1"
    const val USER_POOL = "af-south-1_8iVktR1fi"
    /** The phone apps' own sign-in connection, separate from the web app's. */
    const val CLIENT = "64mi8vm7qni5uudmvi4nahn33r"
}
