# Payment Tracker

Track recurring payments (installment plans and subscriptions) with due dates and reminders.
Each user signs in and sees only their own list.

Live: https://vishalkodam.github.io/Payment_tracker/

## Setup
1. Create a Firebase project and add a Web app.
2. Authentication → enable **Email/Password** and **Google**; add `vishalkodam.github.io` under Authorized domains.
3. Firestore Database → create it, then paste `firestore.rules` into the Rules tab and publish.
4. Put the web app config in `config.js`.
