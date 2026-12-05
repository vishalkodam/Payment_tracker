"""Daily email reminders for Payment Tracker.

Reads every user's plans from Firestore (users/{uid}/plans/{id}) and emails the
account owner when a payment is due in exactly `rem` days, or due today.
Runs from GitHub Actions; see .github/workflows/reminders.yml.

Env:
  FIREBASE_SERVICE_ACCOUNT  service account JSON (string)
  GMAIL_USER                Gmail address that sends the mail
  GMAIL_APP_PASSWORD        16-character Gmail app password
  TZ_NAME                   time zone for "today" (default America/Chicago)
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


def main():
    cred = credentials.Certificate(json.loads(os.environ["FIREBASE_SERVICE_ACCOUNT"]))
    firebase_admin.initialize_app(cred)
    db = firestore.client()
    today = dt.datetime.now(ZoneInfo(os.environ.get("TZ_NAME") or "America/Chicago")).date()
    dry = os.environ.get("DRY_RUN") == "1"

    due = defaultdict(list)  # uid -> [(days, date, name, amount)]
    for snap in db.collection_group("plans").stream():
        owner = snap.reference.parent.parent
        if owner is None or owner.parent.id != "users":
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
            due[owner.id].append((days, d, str(p.get("name", "Payment")), amount_at(p, i)))

    if not due:
        print(f"{today}: nothing to remind.")
        return

    sender = "".join((os.environ.get("GMAIL_USER") or "").split())
    pw = "".join((os.environ.get("GMAIL_APP_PASSWORD") or "").split())  # drops spaces, NBSPs, newlines
    smtp = None
    if not dry:
        print(f"sender looks like an email: {'@' in sender}; app password length: {len(pw)} (should be 16)")
        try:
            smtp = smtplib.SMTP_SSL("smtp.gmail.com", 465, timeout=30)
            smtp.login(sender, pw)
        except (smtplib.SMTPException, OSError) as e:
            print(f"port 465 login failed ({e!r}); trying 587 with STARTTLS")
            smtp = smtplib.SMTP("smtp.gmail.com", 587, timeout=30)
            smtp.ehlo()
            smtp.starttls()
            smtp.ehlo()
            print("server auth methods:", smtp.esmtp_features.get("auth"))
            smtp.user, smtp.password = sender, pw
            code, resp = smtp.auth("LOGIN", smtp.auth_login, initial_response_ok=False)
            print("login reply code:", code)
    try:
        for uid, items in due.items():
            try:
                email = auth.get_user(uid).email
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
    finally:
        if smtp:
            smtp.quit()


if __name__ == "__main__":
    main()
