import os

# The fake provider runs on plain HTTP on loopback; Authlib refuses that by default.
os.environ.setdefault("OAUTHLIB_INSECURE_TRANSPORT", "1")
# Do not emit a warning if the validity check of a session with a short max_age runs slowly.
os.environ.setdefault("PYTHONWARNINGS", "ignore::DeprecationWarning")
