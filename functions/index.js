// E-point ödəniş nəticəsini qəbul edən funksiya (result_url)
const { onRequest, onCall, HttpsError } = require("firebase-functions/v2/https");
const { onDocumentWritten } = require("firebase-functions/v2/firestore");
const { defineSecret } = require("firebase-functions/params");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, FieldValue } = require("firebase-admin/firestore");
const crypto = require("crypto");

initializeApp();

// Açar kodda YAZILMIR, Firebase Secret-də saxlanılır
const PRIVATE_KEY = defineSecret("EPOINT_PRIVATE_KEY");

/* Sifarişin minimum məbləği serverdəki qiymətlərdən hesablanır (totalAmount-u müştəri yazır) */
async function minimumTotal(t, order) {
  const db = getFirestore();
  const items = Array.isArray(order.items) ? order.items : [];
  if (!items.length || !order.restaurantId) return Infinity;
  const ps = await t.get(db.collection("products").where("restaurantId", "==", order.restaurantId));
  let sum = 0;
  for (const item of items) {
    const prices = ps.docs.map((d) => d.data())
      .filter((x) => (x.name || "Adsız məhsul") === item.name)
      .map((x) => (parseFloat(x.price) || 0) * (1 - (parseFloat(x.discountPercent) || 0) / 100));
    if (!prices.length) return Infinity;
    sum += Math.round(Math.min(...prices) * 100) / 100;
  }
  if (order.couponCode) {
    const codes = await t.get(db.collection("promoCodes"));
    const c = codes.docs.map((d) => d.data())
      .find((x) => String(x.code || "").toUpperCase() === String(order.couponCode).toUpperCase());
    if (c) sum -= c.discountType === "fixed" ? Number(c.discountValue) || 0 : sum * (Number(c.discountValue) || 0) / 100;
  }
  return Math.max(0, sum);
}

exports.epointResult = onRequest(
  { region: "europe-west1", secrets: [PRIVATE_KEY] },
  async (req, res) => {
    if (req.method !== "POST") return res.status(405).send("POST only");

    const { data, signature } = req.body || {};
    if (typeof data !== "string" || typeof signature !== "string") {
      return res.status(400).send("Bad request");
    }

    // İmza yoxlaması: base64(sha1(private_key + data + private_key))
    const key = PRIVATE_KEY.value().trim();
    const expected = crypto.createHash("sha1").update(key + data + key).digest("base64");
    const a = Buffer.from(signature);
    const b = Buffer.from(expected);
    if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) {
      return res.status(403).send("Bad signature");
    }

    const p = JSON.parse(Buffer.from(data, "base64").toString("utf8"));
    const orderId = String(p.order_id || "");
    if (!orderId || orderId.includes("/")) return res.status(400).send("No order_id");

    const db = getFirestore();
    const ref = db.collection("orders").doc(orderId);

    await db.runTransaction(async (t) => {
      const snap = await t.get(ref);
      if (!snap.exists || snap.get("paymentStatus") === "paid") return;

      const floor = await minimumTotal(t, snap.data());
      const paidEnough = Math.abs(Number(p.amount) - Number(snap.get("totalAmount"))) < 0.01 && Number(p.amount) >= floor - 0.01;
      const status = p.status !== "success" ? "failed" : paidEnough ? "paid" : "amount_mismatch";

      t.update(ref, {
        paymentStatus: status,
        ...(status === "paid" ? { paymentMethodLabel: "Kart (onlayn) ✅ ödənilib" } : {}),
        paymentTransaction: p.transaction || null,
        paymentUpdatedAt: FieldValue.serverTimestamp(),
      });
    });

    res.status(200).send("OK");
  }
);

/* ===== Onlayn kart ödənişinin başlanğıcı (Epoint) ===== */
const PUBLIC_KEY = defineSecret("EPOINT_PUBLIC_KEY");

exports.createCardPayment = onCall({ region: "europe-west1", secrets: [PUBLIC_KEY, PRIVATE_KEY] }, async (req) => {
  const uid = req.auth && req.auth.uid;
  const orderId = String((req.data && req.data.orderId) || "");
  if (!uid) throw new HttpsError("unauthenticated", "Daxil olun");
  if (!orderId || orderId.includes("/")) throw new HttpsError("invalid-argument", "orderId");
  const db = getFirestore();
  const amount = await db.runTransaction(async (t) => {
    const snap = await t.get(db.collection("orders").doc(orderId));
    const o = snap.data();
    if (!o || o.userId !== uid) throw new HttpsError("permission-denied", "Sifariş tapılmadı");
    if (o.paymentStatus === "paid" || o.status === "cancelled") throw new HttpsError("failed-precondition", "Bu sifariş üçün ödəniş mümkün deyil");
    const total = Number(o.totalAmount);
    if (!(total > 0) || total < (await minimumTotal(t, o)) - 0.01) throw new HttpsError("failed-precondition", "Məbləğ uyğun deyil");
    return total;
  });
  const key = PRIVATE_KEY.value().trim();
  const data = Buffer.from(JSON.stringify({
    public_key: PUBLIC_KEY.value().trim(), amount: amount.toFixed(2), currency: "AZN", language: "az",
    order_id: orderId, description: "Go Route sifarişi",
    success_redirect_url: "https://seymur048ibrahimov-wq.github.io/go-route-user/",
    error_redirect_url: "https://seymur048ibrahimov-wq.github.io/go-route-user/"
  })).toString("base64");
  const signature = crypto.createHash("sha1").update(key + data + key).digest("base64");
  const r = await fetch("https://epoint.az/api/1/request", { method: "POST", body: new URLSearchParams({ data, signature }) });
  const out = await r.json().catch(() => ({}));
  if (out.status !== "success" || !out.redirect_url) throw new HttpsError("unavailable", out.message || "Ödəniş səhifəsi açılmadı");
  return { url: out.redirect_url };
});

/* ===== Pul kisəsi, hədiyyə kartı, Plus =====
   Firestore təhlükəsizlik qaydaları yazılana qədər BAĞLIDIR: hazırda istənilən istifadəçi
   balansını özü dəyişə bilər. Qaydalardan sonra true edin (tətbiqdəki WALLET_ENABLED ilə birlikdə). */
const WALLET_FEATURES = false;
function walletUser(req) {
  if (!WALLET_FEATURES) throw new HttpsError("failed-precondition", "Bu funksiya hələ aktiv deyil");
  if (!req.auth || !req.auth.uid) throw new HttpsError("unauthenticated", "Daxil olun");
  return req.auth.uid;
}
const money = (n) => Math.round(n * 100) / 100;

exports.redeemGiftCard = onCall({ region: "europe-west1" }, async (req) => {
  const uid = walletUser(req);
  const code = String((req.data && req.data.code) || "").trim().toUpperCase();
  if (!code) throw new HttpsError("invalid-argument", "Kodu daxil edin");
  const db = getFirestore();
  const found = await db.collection("giftCards").where("code", "==", code).limit(1).get();
  if (found.empty) throw new HttpsError("not-found", "Kart tapılmadı");
  return db.runTransaction(async (t) => {
    const card = await t.get(found.docs[0].ref);
    const c = card.data();
    if (!c || c.used || (c.expiresAt && c.expiresAt < Date.now())) throw new HttpsError("failed-precondition", "Kart istifadə olunub və ya müddəti bitib");
    const amount = money(Number(c.amount) || 0);
    t.update(card.ref, { used: true, usedBy: uid, usedAt: Date.now() });
    t.set(db.collection("users").doc(uid), { walletBalance: FieldValue.increment(amount) }, { merge: true });
    t.set(db.collection("walletTransactions").doc(), { userId: uid, amount, reason: "Hədiyyə kartı " + code, type: "gift_card", createdAt: Date.now() });
    return { amount };
  });
});

exports.payOrderWithWallet = onCall({ region: "europe-west1" }, async (req) => {
  const uid = walletUser(req);
  const orderId = String((req.data && req.data.orderId) || "");
  if (!orderId || orderId.includes("/")) throw new HttpsError("invalid-argument", "orderId");
  const db = getFirestore();
  return db.runTransaction(async (t) => {
    const ref = db.collection("orders").doc(orderId), userRef = db.collection("users").doc(uid);
    const [snap, user] = await t.getAll(ref, userRef);
    const o = snap.data();
    if (!o || o.userId !== uid || o.status === "cancelled") throw new HttpsError("permission-denied", "Sifariş tapılmadı");
    if (o.paymentStatus === "paid") return { ok: true };
    const total = money(Number(o.totalAmount));
    if (!(total > 0) || total < (await minimumTotal(t, o)) - 0.01) throw new HttpsError("failed-precondition", "Məbləğ uyğun deyil");
    if ((Number(user.get("walletBalance")) || 0) < total) throw new HttpsError("failed-precondition", "Balans kifayət etmir");
    t.update(userRef, { walletBalance: FieldValue.increment(-total) });
    t.update(ref, { paymentStatus: "paid", paidFromWallet: total, paymentMethodLabel: "Pul kisəsi ✅ ödənilib" });
    t.set(db.collection("walletTransactions").doc(), { userId: uid, amount: -total, reason: "Sifariş " + orderId.slice(0, 6), type: "order", createdAt: Date.now() });
    return { ok: true };
  });
});

exports.refundWalletOrder = onDocumentWritten({ document: "orders/{id}", region: "europe-west1" }, async (event) => {
  if (!WALLET_FEATURES) return;
  const after = event.data && event.data.after && event.data.after.data();
  if (!after || after.status !== "cancelled" || !after.paidFromWallet || after.walletRefunded) return;
  const db = getFirestore(), ref = event.data.after.ref;
  await db.runTransaction(async (t) => {
    const o = (await t.get(ref)).data();
    if (!o || o.walletRefunded) return;
    t.update(ref, { walletRefunded: true });
    t.set(db.collection("users").doc(o.userId), { walletBalance: FieldValue.increment(o.paidFromWallet) }, { merge: true });
    t.set(db.collection("walletTransactions").doc(), { userId: o.userId, amount: o.paidFromWallet, reason: "Ləğv olunan sifariş", type: "refund", createdAt: Date.now() });
  });
});

exports.subscribePlus = onCall({ region: "europe-west1" }, async (req) => {
  const uid = walletUser(req);
  const db = getFirestore();
  return db.runTransaction(async (t) => {
    const userRef = db.collection("users").doc(uid);
    const [pr, user] = await t.getAll(db.collection("settings").doc("pricing"), userRef);
    const price = money(Number(pr.get("plusPrice")) || 0);
    if (!pr.get("plusEnabled") || !(price > 0)) throw new HttpsError("failed-precondition", "Plus hazırda satılmır");
    if ((Number(user.get("walletBalance")) || 0) < price) throw new HttpsError("failed-precondition", "Balans kifayət etmir");
    const until = Math.max(Date.now(), Number(user.get("plusUntil")) || 0) + 30 * 86400000;
    t.update(userRef, { walletBalance: FieldValue.increment(-price), plusUntil: until });
    t.set(db.collection("walletTransactions").doc(), { userId: uid, amount: -price, reason: "Go Route Plus (30 gün)", type: "plus", createdAt: Date.now() });
    return { until };
  });
});
