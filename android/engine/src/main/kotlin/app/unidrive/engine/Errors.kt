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

/** The person (or the app closing) cancelled a transfer. */
class CancelledException(message: String = "The transfer was cancelled.") : UniDriveException(message)

/** Google sign-in expired or was revoked: the account must be reconnected. */
class AuthExpiredException(message: String = "Google sign-in expired or was revoked. Reconnect this account.") :
    UniDriveException(message)

/** Google Drive answered with an error. [status] is the HTTP status (0 = no answer). */
class DriveException(val status: Int, message: String, cause: Throwable? = null) : UniDriveException(message, cause)

/** A path or name that is not allowed (see spec: no "..", slashes or control characters). */
class InvalidPathException(message: String) : UniDriveException(message)

/** Something asked for does not exist in the pool. */
class NotFoundException(message: String) : UniDriveException(message)

/** A file is not complete on the drives (a piece is missing on every copy). */
class IncompleteException(message: String) : UniDriveException(message)

/** Something is already at that path. */
class AlreadyExistsException(message: String) : UniDriveException(message)

/** The drives do not have room for what the person is storing. */
class InsufficientSpaceException(message: String) : UniDriveException(message)
