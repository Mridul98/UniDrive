package app.unidrive.engine

/** Base class for problems the person can be told about in plain words. */
open class UniDriveException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** Stored data failed its integrity check (wrong key, damaged or truncated). */
class IntegrityException(message: String) : UniDriveException(message)

/** Data was written by a newer UniDrive than this one understands. */
class UnsupportedFormatException(message: String) : UniDriveException(message)

/** A pairing code, passphrase or key that is not valid. */
class InvalidInputException(message: String) : UniDriveException(message)
