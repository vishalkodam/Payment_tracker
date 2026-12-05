"""Daily email reminders for Payment Tracker.

Reads every user's plans from Firestore (users/{uid}/plans/{id}) and emails the
account owner when a payment is due in exactly `rem` days, or due today.
Runs hourly from GitHub Actions (see .github/workflows/reminders.yml); each user
is emailed once, during SEND_HOUR in their own time zone (users/{uid}/meta/profile.tz).

Env:
  FIREBASE_SERVICE_ACCOUNT  service account JSON (string)
  GMAIL_USER                Gmail address that sends the mail
  GMAIL_APP_PASSWORD        16-character Gmail app password
  TZ_NAME                   fallback time zone for users with none saved (default America/Chicago)
  SEND_HOUR                 local hour to send (default 7)
  FORCE                     "1" to ignore the send hour and the once-a-day check
  DRY_RUN                   "1" to print instead of sending
"""
import calendar
from decimal import ROUND_HALF_UP, Decimal
import datetime as dt
import json
import os
import smtplib
from collections import defaultdict
from email.message import EmailMessage
from zoneinfo import ZoneInfo

import firebase_admin
from firebase_admin import auth, credentials, firestore

APP_URL = "https://vishalkodam.github.io/Payment_tracker/"
DEFAULT_TZ = ZoneInfo(os.environ.get("TZ_NAME") or "America/Chicago")  # for users with no saved zone
SEND_HOUR = int(os.environ.get("SEND_HOUR") or 7)  # local hour to send reminders


def num(v, default=0.0):
    try:
        return float(v)
    except (TypeError, ValueError):
        return default


def due_date(p, i):
    y, m = (int(x) for x in str(p["first"]).split("-")[:2])
    t = (m - 1) + i
    yy, mm = y + t // 12, t % 12 + 1
    day = min(max(int(num(p.get("day"), 1)), 1), calendar.monthrange(yy, mm)[1])
    return dt.date(yy, mm, day)


def r2(x):
    return float(Decimal(repr(x)).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP))


def amount_at(p, i):
    if p.get("kind") == "sub":
        return num(p.get("amount"))
    n = max(1, int(num(p.get("months"), 1)))
    total = num(p.get("total"))
    r = num(p.get("apr")) / 1200
    base = r2(total * r / (1 - (1 + r) ** -n)) if r else r2(total / n)
    if not r and i == n - 1:
        return r2(total - base * (n - 1))
    return base


def is_done(p):
    return p.get("kind") != "sub" and int(num(p.get("paid"))) >= int(num(p.get("months")))


def fmt(d):
    return d.strftime("%a, %b ") + str(d.day)


def user_zone(name):
    try:
        return ZoneInfo(str(name)) if name else DEFAULT_TZ
    except Exception:
        return DEFAULT_TZ


def main():
    cred = credentials.Certificate(json.loads(os.environ["FIREBASE_SERVICE_ACCOUNT"]))
    firebase_admin.initialize_app(cred)
    db = firestore.client()
    dry = os.environ.get("DRY_RUN") == "1"
    force = os.environ.get("FORCE") == "1"  # ignore send hour and already-sent check (manual tests)
    now = dt.datetime.now(dt.timezone.utc)

    # Each user's time zone and last-sent date live in users/{uid}/meta/profile.
    profiles = {}
    for snap in db.collection_group("meta").stream():
        owner = snap.reference.parent.parent
        if snap.id == "profile" and owner is not None and owner.parent.id == "users":
            profiles[owner.id] = snap.to_dict() or {}

    due = defaultdict(list)  # uid -> [(days, date, name, amount)]
    today_for = {}  # uid -> that user's local date
    for snap in db.collection_group("plans").stream():
        owner = snap.reference.parent.parent
        if owner is None or owner.parent.id != "users":
            continue
        uid = owner.id
        if uid not in today_for:
            prof = profiles.get(uid, {})
            local = now.astimezone(user_zone(prof.get("tz")))
            if not force and (local.hour != SEND_HOUR or prof.get("lastSent") == local.date().isoformat()):
                today_for[uid] = None  # not this user's reminder hour, or already emailed today
            else:
                today_for[uid] = local.date()
        today = today_for[uid]
        if today is None:
            continue
        p = snap.to_dict() or {}
        try:
            if is_done(p) or p.get("email") is False:
                continue
            i = int(num(p.get("paid")))
            d = due_date(p, i)
        except Exception as e:  # skip malformed plans
            print(f"skip {snap.reference.path}: {e}")
            continue
        days = (d - today).days
        rem = int(num(p.get("rem"), 3))
        if days == rem or days == 0:
            due[uid].append((days, d, str(p.get("name", "Payment")), amount_at(p, i)))

    checked = sum(1 for t in today_for.values() if t is not None)
    print(f"{now:%Y-%m-%d %H:%M} UTC: {checked} user(s) at their {SEND_HOUR}:00 hour, {len(due)} with reminders.")
    if not due:
        return

    sender = "".join((os.environ.get("GMAIL_USER") or "").split())
    pw = "".join((os.environ.get("GMAIL_APP_PASSWORD") or "").split())  # drops spaces, NBSPs, newlines
    smtp = None
    if not dry:
        smtp = smtplib.SMTP_SSL("smtp.gmail.com", 465, timeout=30)
        smtp.login(sender, pw)
    try:
        for uid, items in due.items():
            try:
                user = auth.get_user(uid)
                email = user.email if user.email_verified else None
            except Exception as e:
                print(f"no user {uid}: {e}")
                continue
            if not email:
                continue
            items.sort(key=lambda x: x[1])
            lines = [
                f"- {name}: ${amt:,.2f} {'due TODAY' if days == 0 else f'due in {days} day' + ('s' if days != 1 else '')} ({fmt(d)})"
                for days, d, name, amt in items
            ]
            total = sum(x[3] for x in items)
            first = items[0]
            subject = (
                f"Payment due today: {first[2]} ${first[3]:,.2f}"
                if len(items) == 1 and first[0] == 0
                else f"Upcoming payment: {first[2]} ${first[3]:,.2f} on {fmt(first[1])}"
                if len(items) == 1
                else f"{len(items)} payments coming up (${total:,.2f})"
            )
            body = "Hi,\n\nReminder from Payment Tracker:\n\n" + "\n".join(lines) + \
                f"\n\nMark them paid here: {APP_URL}\n"
            if dry:
                print(f"--- to {email}\n{subject}\n{body}")
                continue
            msg = EmailMessage()
            msg["From"] = f"Payment Tracker <{sender}>"
            msg["To"] = email
            msg["Subject"] = subject
            msg.set_content(body)
            smtp.send_message(msg)
            print(f"sent {len(items)} reminder(s) to user {uid}")
            db.document(f"users/{uid}/meta/profile").set({"lastSent": today_for[uid].isoformat()}, merge=True)
    finally:
        if smtp:
            smtp.quit()


if __name__ == "__main__":
    main()
