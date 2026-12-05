# Payment Tracker

A free, serverless app for tracking recurring payments (installment plans and subscriptions) with due dates, reminder windows, daily email reminders and an Android home-screen widget.

**Live app:** https://vishalkodam.github.io/Payment_tracker/
**Android app (APK):** https://github.com/vishalkodam/Payment_tracker/releases/latest/download/PaymentTracker.apk

---

## Contents

- [Features](#features)
- [Architecture](#architecture)
- [Tech stack](#tech-stack)
- [Repository structure](#repository-structure)
- [Data model](#data-model)
- [Security](#security)
- [Setup](#setup)
- [Usage](#usage)
- [Limitations](#limitations)

---

## Features

| Area | What it does |
|---|---|
| **Payments dashboard** | One list of every item with its next payment and due date, sorted by what's due first. Tap a row for details: totals, progress, remaining balance, reminder date and the next four payments. |
| **Installment plans** | Total price, number of months and APR (0% or interest-bearing, amortized). The last 0% payment absorbs rounding so the plan totals exactly. |
| **Subscriptions** | Fixed monthly bills with no end date. |
| **Due dates** | Any day of the month; days 29 to 31 fall back to the last day of shorter months. |
| **Reminders** | Per-payment "remind N days before" window, highlighted in the app and widget. |
| **Email reminders** | A daily job emails each user at their login address when a payment enters its reminder window and again on the due day. This can be turned off per payment. |
| **Accounts** | Email/password or Google sign-in. Email verification is required, and only Gmail, Yahoo and Outlook addresses are accepted. |
| **Android widget** | Home-screen widget with the next four payments, the monthly total and a refresh button. It is linked to an account through a private code. |

---

## Architecture

All components run on free tiers. There is no server to maintain: the web app talks to Firebase directly, GitHub Actions handles scheduled work and builds, and the Android widget reads a read-only summary over the Firestore REST API.

```mermaid
flowchart LR
    subgraph Client["Clients"]
        WEB["Web app<br/>(GitHub Pages)<br/>index.html"]
        AND["Android app + widget<br/>(Kotlin, APK)"]
    end

    subgraph Firebase["Firebase (Spark plan)"]
        AUTH["Authentication<br/>Email/Password · Google"]
        FS[("Cloud Firestore<br/>users/{uid}/plans<br/>users/{uid}/meta/widget<br/>widgets/{code}")]
        RULES{{"Security rules"}}
    end

    subgraph GH["GitHub"]
        PAGES["GitHub Pages<br/>(hosts web app)"]
        CRON["Actions: reminders.yml<br/>daily 07:07 CT"]
        BUILD["Actions: android.yml<br/>builds APK"]
        REL["Release: android-latest<br/>PaymentTracker.apk"]
    end

    GMAIL["Gmail SMTP"]
    INBOX["User inbox"]

    PAGES --> WEB
    WEB -- "sign in" --> AUTH
    WEB -- "read/write own plans<br/>+ publish widget summary" --> RULES --> FS
    AND -- "GET widgets/{code}<br/>(REST, read-only)" --> RULES
    CRON -- "Admin SDK<br/>(service account)" --> FS
    CRON -- "look up email" --> AUTH
    CRON --> GMAIL --> INBOX
    BUILD --> REL -. "download & install" .-> AND
```

### How the pieces interact

1. **Web app.** A single static page served by GitHub Pages. It loads the Firebase JS SDK from Google's CDN, signs the user in and subscribes to `users/{uid}/plans` in real time. All payment math (amortization, due dates, reminder windows) runs in the browser.
2. **Widget summary.** When a user creates a widget code, the web app writes a compact JSON summary of upcoming payments to `widgets/{code}` and keeps it up to date whenever plans change.
3. **Android app.** It stores the code, fetches `widgets/{code}` through the Firestore REST API with no login, caches the result and renders the widget. It refreshes every 30 minutes, when the refresh button is tapped, and on connect.
4. **Email reminders.** A scheduled GitHub Actions workflow runs `scripts/send_reminders.py` daily. It reads every plan with the Firebase Admin SDK, finds payments whose days-until-due equals the reminder window or zero, groups them per user and sends one email per user through Gmail SMTP. Unverified accounts are skipped.
5. **Android build.** Every push that touches `android/` builds a signed APK and publishes it to the `android-latest` release, so the download link never changes.

### Reminder flow

```mermaid
sequenceDiagram
    participant C as GitHub Actions (daily)
    participant F as Firestore
    participant A as Firebase Auth
    participant G as Gmail SMTP
    participant U as User
    C->>F: collection_group("plans").stream()
    F-->>C: all plans
    C->>C: next due date per plan<br/>days == remind days or 0?
    loop each user with due payments
        C->>A: get_user(uid)
        A-->>C: email (verified only)
        C->>G: send reminder email
        G-->>U: "Upcoming payment: iPhone $54.13 on Dec 30"
    end
```

---

## Tech stack

| Layer | Technology |
|---|---|
| Web front end | HTML, CSS, vanilla JavaScript (single file, no build step) |
| Hosting | GitHub Pages |
| Auth and database | Firebase Authentication, Cloud Firestore (JS SDK 10.12.2) |
| Scheduled jobs | GitHub Actions cron, Python 3.12, `firebase-admin` |
| Email | Gmail SMTP with an app password |
| Android | Kotlin, Android SDK (min 26, target 34), `AppWidgetProvider` with `RemoteViews`; no third-party libraries |
| Android CI/CD | GitHub Actions, Gradle 8.9, AGP 8.7.3, published with `softprops/action-gh-release` |

---

## Repository structure

```
.
├── index.html                  # Web app (UI, payment logic, Firebase auth + Firestore)
├── config.js                   # Firebase web config (public by design)
├── firestore.rules             # Firestore security rules (paste into the Firebase console)
├── scripts/
│   └── send_reminders.py       # Daily email reminder job
├── android/                    # Android widget app (Gradle project)
│   ├── app/src/main/java/com/vishalkodam/paytracker/
│   │   ├── MainActivity.kt     # Connect screen (code entry, deep link, pin widget)
│   │   ├── PaymentWidget.kt    # Home-screen widget provider
│   │   └── WidgetData.kt       # Firestore REST fetch, cache, formatting
│   ├── app/src/main/res/       # Layouts, widget config, icons
│   └── widget-signing.keystore # Fixed signing key so updates install in place
└── .github/workflows/
    ├── reminders.yml           # Daily reminder job (cron + manual run)
    └── android.yml             # Builds and publishes the APK
```

---

## Data model

**`users/{uid}/plans/{planId}`**: one document per payment.

| Field | Type | Description |
|---|---|---|
| `name` | string | Display name, e.g. "iPhone" |
| `kind` | `"inst"` \| `"sub"` | Installment plan or subscription |
| `total`, `months`, `apr` | number | Installment terms |
| `amount` | number | Monthly amount (subscriptions) |
| `day` | number | Due day of month (1 to 31) |
| `first` | string | First payment month, `YYYY-MM` |
| `rem` | number | Remind N days before |
| `paid` | number | Payments made so far |
| `email` | boolean | Send email reminders |

**`users/{uid}/meta/widget`**: `{ token }`, the user's current widget code.

**`widgets/{code}`**: `{ uid, json, updated }`, where `json` holds `{ v, month, items: [{ n, a, d, r }] }`, the next payments for the widget.

---

## Security

- **Per-user isolation:** Firestore rules allow a user to read and write only `users/{their uid}/…`.
- **Verified, allowed emails:** rules also require `email_verified == true` and a Gmail, Yahoo or Outlook address. The web app enforces the same rules and blocks other domains at sign-up and sign-in, including Google Workspace accounts.
- **Widget codes:** 16 random characters (about 79 bits). Anyone with a code can read that one summary document, but can't list, change or delete it. Users can revoke a code and issue a new one at any time.
- **Secrets:** the Firebase service account and Gmail app password exist only as GitHub Actions secrets. `config.js` contains the public Firebase web config, which is safe to publish because access is enforced by the rules.
- **APK signing:** the signing keystore is committed so builds are reproducible and updates install in place. Install the APK only from this repository's releases.

---

## Setup

To run your own copy:

### 1. Firebase
1. Create a Firebase project and register a **Web app**. Copy its config into `config.js`.
2. **Authentication:** enable **Email/Password** and **Google**. Under *Settings → Authorized domains*, add `<your-username>.github.io`.
3. **Firestore:** create a database in production mode and publish the rules from [`firestore.rules`](firestore.rules).

### 2. GitHub Pages
*Settings → Pages →* Source: **Deploy from a branch**, branch **main**, folder **/ (root)**.

### 3. Email reminders
Add three repository secrets under *Settings → Secrets and variables → Actions*:

| Secret | Value |
|---|---|
| `FIREBASE_SERVICE_ACCOUNT` | Contents of the service account JSON (*Firebase → Project settings → Service accounts → Generate new private key*) |
| `GMAIL_USER` | Sending Gmail address |
| `GMAIL_APP_PASSWORD` | 16-character [Gmail app password](https://myaccount.google.com/apppasswords) (requires 2-Step Verification) |

Test from *Actions → Payment reminders → Run workflow* with **dry run** on to print emails without sending.

### 4. Android app
Push any change under `android/` or run *Actions → Android widget app → Run workflow*. The APK is published to the `android-latest` release. In `android/.../WidgetData.kt`, update `PROJECT`, `API_KEY` and `TRACKER_URL` for your own project.

---

## Usage

1. Open the web app and create an account. Verify your email from the link sent to your inbox.
2. Tap **+ Add payment** and enter the item, terms, due day and reminder window.
3. Tap a row for details; use **Mark paid** after each payment.
4. **Android widget:** tap **Android widget** in the web app, download the APK, install it, then tap **Open in app** to connect. Add the widget from the app or from your home screen's widget picker.

---

## Limitations

- **Scheduled job pauses:** GitHub pauses scheduled workflows after 60 days without repository activity. GitHub sends an email, and the job can be re-enabled from the Actions tab.
- **Email volume:** Gmail SMTP sends about 500 emails per day.
- **Reminder time zone:** reminder days are calculated in `America/Chicago`. Change `TZ_NAME` in `reminders.yml` if needed.
- **Android distribution:** the Android app is installed manually from the APK and is not on the Google Play Store, so updates are not automatic.
- **Widget refresh:** the widget updates about every 30 minutes, which is Android's minimum for widgets, or when the refresh button is tapped.
