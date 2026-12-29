// E-point ödəniş nəticəsini qəbul edən funksiya (result_url)
const { onRequest } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, FieldValue } = require("firebase-admin/firestore");
const crypto = require("crypto");

initializeApp();

// Açar kodda YAZILMIR, Firebase Secret-də saxlanılır
const PRIVATE_KEY = defineSecret("EPOINT_PRIVATE_KEY");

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

/* Sifarişin minimum məbləği serverdəki qiymətlərdən hesablanır (totalAmount-u müştəri yazır) */
    async function minimumTotal(t, order) {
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

    await db.runTransaction(async (t) => {
      const snap = await t.get(ref);
      if (!snap.exists || snap.get("paymentStatus") === "paid") return;

      const floor = await minimumTotal(t, snap.data());
      const paidEnough = Math.abs(Number(p.amount) - Number(snap.get("totalAmount"))) < 0.01 && Number(p.amount) >= floor - 0.01;
      const status = p.status !== "success" ? "failed" : paidEnough ? "paid" : "amount_mismatch";

      t.update(ref, {
        paymentStatus: status,
        paymentTransaction: p.transaction || null,
        paymentUpdatedAt: FieldValue.serverTimestamp(),
      });
    });

    res.status(200).send("OK");
  }
);
