# Go Route müştəri tətbiqi — native Android (Google giriş + push)

Tətbiq Play-də artıq TWA yox, native Android qabığı olur (kuryer tətbiqi kimi). Üstünlüyü: Google ilə giriş telefonun hesab pəncərəsi ilə işləyir, push bildirişi bağlı tətbiqdə də gəlir.
Tətbiq GitHub Pages saytını yükləyir: saytı yeniləyəndə (push) istifadəçilərə dərhal çatır, Play-ə yenidən yükləmək lazım deyil.

## 1) Firebase: Android tətbiqi com.goroute.user
1. Firebase → layihə GOROUTE (bkaugo) → ⚙️ Project settings → **Add app → Android**. Paket adı: `com.goroute.user`.
2. **Add fingerprint** ilə bu açarların SHA-1 və SHA-256-sını əlavə edin:
   - Play Console → Go Route (müştəri) → «Подписи приложений» / App signing: imza açarı (klassik və postkvant) və upload açarı.
   - Codemagic-dəki keystore (aşağıdakı addım 2).
3. **google-services.json** faylını endirin və repo-nun ən üst qovluğuna yükləyin (adı dəyişməsin).

## 2) Codemagic keystore
Teams → Code signing identities → Android keystores → müştəri tətbiqinin PWABuilder paketindəki `signing.keystore` (şifrə/alias `signing-key-info.txt`-də). Reference name: `goroute_user_keystore`.

## 3) Build
Codemagic → `go-route-user` → workflow **Go Route Android (AAB)** → Start new build. `codemagic.yaml`-da `VERSION_CODE_BASE` Play-dəki ən son versionCode-dan böyük olmalıdır (indi 1000).

## 4) Play
Closed testing → Create new release → `.aab` → Review → Rollout.

## 5) Yoxlama
Google ilə giriş düyməsinə toxunun. Xəta çıxsa, ekrandakı mətnin sonundakı `SHA1:` dəyərini Firebase-dəki fingerprint siyahısı ilə tutuşdurun.
