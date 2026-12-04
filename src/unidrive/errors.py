"""Domain errors. Messages are safe to show to the user (no secrets, no internals)."""


class UniDriveError(Exception):
    """Base class for expected, user-facing errors."""


class Cancelled(UniDriveError):
    """The transfer was stopped because the app is closing."""


class InvalidPath(UniDriveError):
    pass


class NotFound(UniDriveError):
    pass


class AlreadyExists(UniDriveError):
    pass


class NotADirectory(UniDriveError):
    pass


class IsADirectory(UniDriveError):
    pass


class DirectoryNotEmpty(UniDriveError):
    pass


class InsufficientSpace(UniDriveError):
    pass


class IntegrityError(UniDriveError):
    """Downloaded bytes did not match the stored checksum."""


class NoAccounts(UniDriveError):
    pass


class ConfigError(UniDriveError):
    pass


class KeyConflict(ConfigError):
    """This computer already has a different encryption key."""


class AuthExpired(UniDriveError):
    """The account's Google sign-in expired or was revoked; it must be reconnected."""


class SignInCancelled(UniDriveError):
    """The user (or a newer sign-in) cancelled a browser sign-in in progress."""
