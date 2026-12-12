package com.vasutraders.app;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseException;
import com.google.firebase.FirebaseTooManyRequestsException;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.PhoneAuthCredential;
import com.google.firebase.auth.PhoneAuthOptions;
import com.google.firebase.auth.PhoneAuthProvider;
import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class MainActivity extends ComponentActivity {
    private static final String PHONE_AUTH_LOG = "TradersPhoneAuth";
    private static final int INK = 0xff1b2b22, MUTED = 0xff53665a, ACCENT = 0xff087c35,
            CANVAS = 0xfff5f7f3, WHITE = 0xffffffff, STROKE = 0xffe0e8de;
    private static final String[] UNIT_NAMES = {"TON", "CFT", "KG", "TRACTOR", "TRUCK"};
    private static final String STOCK = "Inventory", ORDERS = "Orders";
    private static final String IDENTITY_SIGN_IN = "/auth/identity/partner";
    private final TraderApi api = new TraderApi();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private TraderSession storage;
    private JSONObject session;
    private LinearLayout root, body;
    private TextView status;
    private boolean busy, busyWithCredential, authSubpage;
    private int phoneAttempt;
    private String requestedPhone, verificationId;
    private boolean signupFlow, verifiedPhone, registrationForm;
    private String tab = "";
    private int page;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        EdgeToEdge.enable(this);
        storage = new TraderSession(this);
        session = storage.read();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (busy) return;
                if (session == null && authSubpage) returnToLogin();
                else if (session != null && !tab.equals(homeTab())) navigate(homeTab());
                else { setEnabled(false); getOnBackPressedDispatcher().onBackPressed(); setEnabled(true); }
            }
        });
        if (session == null) restoreAuthScreen(state);
        else navigate(homeTab());
    }

    private void restoreAuthScreen(Bundle state) {
        showAuth(state != null && state.getBoolean("signupFlow"));
        FirebaseAuth auth = phoneAuth();
        if (auth == null) return;
        if (state == null) {
            if (auth.getCurrentUser() != null) showVerifiedPhone(auth);
            return;
        }
        requestedPhone = state.getString("requestedPhone");
        verificationId = state.getString("verificationId");
        if (state.getBoolean("verifiedPhone") && auth.getCurrentUser() != null) {
            verifiedPhone = true;
            if (state.getBoolean("registrationForm")) showRegistration(auth);
            else showVerifiedPhone(auth);
        } else if (requestedPhone != null && verificationId != null) {
            showCode(auth, phoneAttempt, requestedPhone, verificationId, signupFlow);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (session == null && requestedPhone != null && verificationId == null
                && !busyWithCredential && !verifiedPhone) {
            FirebaseAuth auth = phoneAuth();
            if (auth != null) sendPhoneCode(auth, requestedPhone, signupFlow, phoneAttempt);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (session != null) return;
        state.putBoolean("signupFlow", signupFlow);
        state.putBoolean("verifiedPhone", verifiedPhone);
        state.putBoolean("registrationForm", registrationForm);
        state.putString("requestedPhone", requestedPhone);
        state.putString("verificationId", verificationId);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private String homeTab() { return STOCK; }
    private String token() { return session == null ? null : session.optString("token"); }

    private FirebaseAuth phoneAuth() {
        return FirebaseApp.getApps(this).isEmpty() ? null : FirebaseAuth.getInstance();
    }

    private void returnToLogin() {
        FirebaseAuth auth = phoneAuth();
        if (auth != null) auth.signOut();
        showAuth(false);
    }

    private void showAuth(boolean signup) {
        phoneAttempt++;
        busy = false;
        authSubpage = signup;
        signupFlow = signup;
        verifiedPhone = false;
        registrationForm = false;
        requestedPhone = null;
        verificationId = null;
        tab = "";
        shell(signup ? "Sign up" : "Login", false);
        LinearLayout card = card();
        paragraph(card, signup ? "Verify your mobile number to register your business."
                : "Enter the mobile number registered to your partner account.");
        EditText mobile = field(card, "Mobile number", "10-digit mobile number", InputType.TYPE_CLASS_PHONE, "");
        mobile.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        addButton(card, "Send verification code", true, () -> {
            String number = value(mobile).replaceAll("[ ()-]", "");
            if (number.startsWith("+91")) number = number.substring(3);
            if (!number.matches("[6-9][0-9]{9}")) { mobile.setError("Enter a valid 10-digit Indian mobile number."); return; }
            FirebaseAuth auth = phoneAuth();
            if (auth == null) {
                report("Phone verification is unavailable in this app build.", true);
                return;
            }
            var user = auth.getCurrentUser();
            if (!signup && user != null && ("+91" + number).equals(user.getPhoneNumber())) {
                showVerifiedPhone(auth);
                return;
            }
            if (user != null) auth.signOut();
            sendPhoneCode(auth, number, signup, ++phoneAttempt);
        });
        if (signup) addButton(card, "Back to login", false, this::returnToLogin);
        else addButton(card, "Sign up", false, () -> showAuth(true));
        addButton(card, "Privacy policy", false, () -> openAccountPage("#privacy"));
    }

    private void sendPhoneCode(FirebaseAuth auth, String number, boolean signup, int attempt) {
        if (BuildConfig.DEBUG) Log.d(PHONE_AUTH_LOG, requestedPhone == null ? "Request started" : "Request resumed");
        requestedPhone = number;
        busy = true;
        report("Requesting a verification code…", false);
        PhoneAuthProvider.verifyPhoneNumber(PhoneAuthOptions.newBuilder(auth)
                .setPhoneNumber("+91" + number)
                .setTimeout(60L, TimeUnit.SECONDS)
                .setActivity(this)
                .setCallbacks(new PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                    @Override public void onVerificationCompleted(PhoneAuthCredential credential) {
                        if (BuildConfig.DEBUG) Log.d(PHONE_AUTH_LOG, "Automatic verification received");
                        if (currentAttempt(attempt) && !busyWithCredential) confirmPhone(auth, attempt, credential);
                    }

                    @Override public void onVerificationFailed(FirebaseException failure) {
                        if (BuildConfig.DEBUG) {
                            String reason = failure instanceof FirebaseAuthException authFailure
                                    ? authFailure.getErrorCode() : failure.getClass().getSimpleName();
                            Log.w(PHONE_AUTH_LOG, "Request failed: " + reason);
                        }
                        if (!currentAttempt(attempt) || busyWithCredential || verificationId != null) return;
                        requestedPhone = null;
                        busy = false;
                        if (failure instanceof FirebaseAuthException authFailure
                                && "ERROR_OPERATION_NOT_ALLOWED".equals(authFailure.getErrorCode())) {
                            report("Phone sign-in is disabled for this app. Contact Vasu Traders support.", true);
                        } else {
                            report(failure instanceof FirebaseTooManyRequestsException
                                    ? "Too many requests. Wait before requesting another code."
                                    : "Unable to send a verification code. Check your number and try again.", true);
                        }
                    }

                    @Override public void onCodeSent(String verificationId, PhoneAuthProvider.ForceResendingToken resendToken) {
                        openCodeEntry(verificationId);
                    }

                    @Override public void onCodeAutoRetrievalTimeOut(String verificationId) {
                        openCodeEntry(verificationId);
                    }

                    private void openCodeEntry(String verificationId) {
                        if (!currentAttempt(attempt) || MainActivity.this.verificationId != null) return;
                        MainActivity.this.verificationId = verificationId;
                        busy = busyWithCredential;
                        showCode(auth, attempt, number, verificationId, signup);
                        if (BuildConfig.DEBUG) Log.d(PHONE_AUTH_LOG, "Code entry opened");
                        if (busyWithCredential) report("Verifying your mobile number…", false);
                    }
                }).build());
    }

    private boolean currentAttempt(int attempt) {
        return !isDestroyed() && phoneAttempt == attempt;
    }

    private void showCode(FirebaseAuth auth, int attempt, String number, String verificationId, boolean signup) {
        authSubpage = true;
        shell("Verify your mobile", false);
        LinearLayout card = card();
        paragraph(card, "Enter the SMS code sent to +91 " + number + ".");
        EditText code = field(card, "SMS verification code", "", InputType.TYPE_CLASS_NUMBER, "");
        code.setAutofillHints("smsOTPCode");
        addButton(card, "Verify code", true, () -> {
            String entered = value(code);
            if (!entered.matches("[0-9]{6}")) { code.setError("Enter the 6-digit code."); return; }
            confirmPhone(auth, attempt, PhoneAuthProvider.getCredential(verificationId, entered));
        });
        addButton(card, "Change mobile number or request a new code", false, () -> showAuth(signup));
        addButton(card, "Back to login", false, this::returnToLogin);
    }

    private void confirmPhone(FirebaseAuth auth, int attempt, PhoneAuthCredential credential) {
        busyWithCredential = true;
        busy = true;
        report("Verifying your mobile number…", false);
        auth.signInWithCredential(credential).addOnCompleteListener(signedIn -> {
            if (!currentAttempt(attempt)) return;
            busyWithCredential = false;
            busy = false;
            if (!signedIn.isSuccessful() || signedIn.getResult().getUser() == null) {
                if (BuildConfig.DEBUG) Log.w(PHONE_AUTH_LOG, "Code verification failed");
                report("Unable to verify that code. Try again or request a new code.", true);
                return;
            }
            if (BuildConfig.DEBUG) Log.d(PHONE_AUTH_LOG, "Code verified");
            phoneAttempt++;
            if (signupFlow) showRegistration(auth);
            else showVerifiedPhone(auth);
        });
    }

    private void showVerifiedPhone(FirebaseAuth auth) {
        authSubpage = true;
        verifiedPhone = true;
        shell("Mobile number verified", false);
        LinearLayout card = card();
        JSONObject details = object();
        addButton(card, "Continue", true, () -> exchangePhone(auth, details));
        addButton(card, "Use a different mobile number", false, this::returnToLogin);
        exchangePhone(auth, details);
    }

    private void exchangePhone(FirebaseAuth auth, JSONObject details) {
        var user = auth.getCurrentUser();
        if (user == null) {
            returnToLogin();
            report("Verify your mobile number again to continue.", true);
            return;
        }
        int attempt = phoneAttempt;
        busy = true;
        report("Connecting to Vasu Traders…", false);
        user.getIdToken(false).addOnCompleteListener(tokenResult -> {
            if (!currentAttempt(attempt)) return;
            busy = false;
            if (tokenResult.getException() instanceof FirebaseAuthInvalidUserException) {
                returnToLogin();
                report("Verify your mobile number again to continue.", true);
                return;
            }
            if (!tokenResult.isSuccessful() || tokenResult.getResult().getToken() == null) {
                report("Unable to complete mobile verification. Try again.", true);
                return;
            }
            JSONObject payload = object("name", details.opt("name"), "address", details.opt("address"),
                    "email", details.opt("email"));
            put(payload, "idToken", tokenResult.getResult().getToken());
            request("POST", IDENTITY_SIGN_IN, payload, response -> {
                JSONObject result = (JSONObject) response;
                if (result.optBoolean("registrationRequired")) {
                    if (signupFlow) showRegistration(auth);
                    else showSignupPrompt(auth);
                    return;
                }
                JSONObject signedIn = result.optJSONObject("session");
                if (signedIn == null) throw new IllegalStateException("Missing Traders session");
                finishSignIn(signedIn);
            });
        });
    }

    private void showSignupPrompt(FirebaseAuth auth) {
        shell("Partner account not found", false);
        LinearLayout card = card();
        paragraph(card, "There is no partner account for this verified mobile number.");
        addButton(card, "Sign up", true, () -> showRegistration(auth));
        addButton(card, "Use a different mobile number", false, this::returnToLogin);
    }

    private void showRegistration(FirebaseAuth auth) {
        authSubpage = true;
        signupFlow = true;
        verifiedPhone = true;
        registrationForm = true;
        shell("Sign up", false);
        LinearLayout card = card();
        paragraph(card, "Mobile number verified.");
        EditText name = field(card, "Business name", "", textInput(), "");
        EditText address = field(card, "Business location", "Street address, city and PIN code", addressInput(), "");
        EditText email = field(card, "Email (optional)", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, "");
        addButton(card, "Sign up", true, () -> {
            if (value(name).isEmpty()) { name.setError("Enter a name."); return; }
            if (value(address).isEmpty()) { address.setError("Enter an address."); return; }
            exchangePhone(auth, object("name", value(name), "address", value(address),
                    "email", value(email).isEmpty() ? null : value(email)));
        });
        addButton(card, "Use a different mobile number", false, this::returnToLogin);
    }

    private void finishSignIn(Object response) {
        session = (JSONObject) response;
        if (saveSession()) navigate(homeTab());
        else {
            session = null;
            returnToLogin();
            report("Unable to save your session. Please sign in again.", true);
        }
    }

    private void navigate(String next) {
        tab = next;
        page = 0;
        if (tab.equals(STOCK)) inventory();
        else orders();
    }

    private void inventory() {
        shell(STOCK, true);
        LinearLayout intro = card();
        paragraph(intro, "Manage available quantities for your business.");
        addButton(intro, "Add material", true, this::addMaterial);
        addButton(intro, "Refresh inventory", false, this::inventory);
        request("GET", "/partner/inventory?page=" + page, null, response -> {
            JSONArray rows = (JSONArray) response;
            if (rows.length() == 0) paragraph(card(), "No materials are listed yet.");
            for (int i = 0; i < rows.length(); i++) stockEntry(rows.optJSONObject(i));
            pagination(rows.length(), this::inventory);
        });
    }

    private void addMaterial() {
        shell("Add material", true);
        LinearLayout card = card();
        String[] materials = getResources().getStringArray(R.array.building_materials);
        int otherMaterial = java.util.Arrays.asList(materials).indexOf(getString(R.string.other_material));
        Spinner material = new Spinner(this, Spinner.MODE_DROPDOWN);
        material.setId(View.generateViewId());
        material.setMinimumHeight(dp(48));
        TextView materialLabel = label("Material");
        materialLabel.setLabelFor(material.getId());
        card.addView(materialLabel);
        material.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, materials));
        card.addView(material);
        LinearLayout customMaterial = column();
        EditText customName = field(customMaterial, "Material name", "Enter a material name", textInput(), "");
        customMaterial.setVisibility(View.GONE);
        card.addView(customMaterial);
        LinearLayout companyField = column();
        EditText company = field(companyField, "Company name (optional)", "e.g. Tata", textInput(), "");
        companyField.setVisibility(View.GONE);
        card.addView(companyField);
        material.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View item, int position, long id) {
                customMaterial.setVisibility(position == otherMaterial ? View.VISIBLE : View.GONE);
                company.setText("");
                companyField.setVisibility(position > 0 && offersCompanyName(materials[position])
                        ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {
                customMaterial.setVisibility(View.GONE);
                companyField.setVisibility(View.GONE);
            }
        });
        TextView unitLabel = label("Quantity type");
        card.addView(unitLabel);
        Spinner units = new Spinner(this);
        units.setContentDescription("Quantity type");
        ArrayAdapter<String> choices = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Ton","CFT","KG","Tractor","Truck"});
        units.setAdapter(choices);
        card.addView(units);
        EditText amount = field(card, "Available quantity", "5", quantityInput("TON"), "");
        units.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> view, View chosen, int position, long id) {
                amount.setInputType(quantityInput(UNIT_NAMES[position]));
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        addButton(card, "Save availability", true, () -> {
            int selection = material.getSelectedItemPosition();
            if (selection <= 0) {
                report("Select a material.", true);
                return;
            }
            String name = selection == otherMaterial ? value(customName) : materials[selection];
            if (name.isEmpty() || name.length() > 100) {
                customName.setError("Enter a material name of up to 100 characters.");
                return;
            }
            String companyName = offersCompanyName(materials[selection]) ? value(company) : "";
            String listingName = companyName.isEmpty() ? name : name + " (" + companyName + ")";
            if (listingName.length() > 100) {
                company.setError("Shorten the material or company name to fit the listing.");
                return;
            }
            String unit = UNIT_NAMES[units.getSelectedItemPosition()];
            BigDecimal qty = quantity(amount, unit, true);
            if (qty == null) return;
            request("POST","/partner/inventory", object("name", listingName, "unit", unit, "quantity", plain(qty)),
                    response -> { navigate(STOCK); Toast.makeText(this, "Availability saved", Toast.LENGTH_SHORT).show(); });
        });
        addButton(card,"Back to inventory",false, () -> navigate(STOCK));
    }

    private static boolean offersCompanyName(String material) {
        return switch (material) {
            case "Sand", "Manufactured Sand (M-Sand)", "Plaster Sand", "Bricks", "Fly Ash Bricks", "Brick Chips" -> false;
            default -> true;
        };
    }

    private void stockEntry(JSONObject stock) {
        LinearLayout card = card();
        String unit = stock.optString("unit");
        heading(card, stock.optString("name"));
        boolean pending = stock.optBoolean("pendingPrice");
        boolean active = stock.optBoolean("active");
        if (pending) paragraph(card, "Awaiting admin pricing");
        if (!active && !pending) {
            paragraph(card, plain(decimal(stock,"quantity")) + " " + unitLabel(unit) + " · Listing hidden");
            return;
        }
        EditText amount = field(card, "Available " + unitLabel(unit), "", quantityInput(unit), plain(decimal(stock,"quantity")));
        addButton(card, "Update stock", true, () -> {
            BigDecimal qty = quantity(amount, unit, true);
            if (qty == null) return;
            request("PUT","/partner/inventory/" + stock.optLong("materialId"),
                    object("quantity",plain(qty), "version",stock.optLong("version")),
                    response -> { inventory(); Toast.makeText(this, "Stock updated", Toast.LENGTH_SHORT).show(); });
        });
    }

    private void orders() {
        shell(ORDERS,true);
        addButton(body,"Refresh orders",false,this::orders);
        request("GET", "/partner/orders?page=" + page,null,response -> {
            JSONArray rows = (JSONArray) response;
            if (rows.length() == 0) paragraph(card(), "No assigned orders on this page.");
            for (int i = 0; i < rows.length(); i++) order(rows.optJSONObject(i));
            pagination(rows.length(), this::orders);
        });
    }

    private void order(JSONObject order) {
        LinearLayout card = card();
        heading(card, order.optString("orderNumber"));
        String state = switch (order.optString("status")) {
            case "SCHEDULED" -> "Scheduled";
            case "DELIVERED" -> "Delivered";
            default -> "Awaiting delivery date";
        };
        paragraph(card, state);
        if (!order.isNull("deliveryDate")) {
            String day = LocalDate.parse(order.optString("deliveryDate")).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
            paragraph(card, "Delivery " + day);
        }
        paragraph(card, order.optString("deliveryAddress"));
        paragraph(card, order.optString("customerName") + " · " + order.optString("customerMobileNo"));
        JSONArray items = order.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            paragraph(card, item.optString("name") + " · " + plain(decimal(item,"quantity")) + " " + unitLabel(item.optString("unit")));
        }
        heading(card, money(decimal(order,"total")));
    }

    private void showAccount() {
        tab = "Account";
        shell(tab, true);
        LinearLayout card = card();
        addButton(card, "Privacy policy", false, () -> openAccountPage("#privacy"));
        addButton(card, "Request account deletion", false, () -> openAccountPage("#delete-account"));
        addButton(card, "Sign out", false, this::signOut);
    }

    private void openAccountPage(String anchor) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.ACCOUNT_URL + anchor)));
        } catch (ActivityNotFoundException unavailable) {
            report("Open " + BuildConfig.ACCOUNT_URL + " in a browser.", true);
        }
    }

    private void signOut() {
        new AlertDialog.Builder(this).setTitle("Sign out?")
                .setNegativeButton("Stay signed in", null).setPositiveButton("Sign out", (dialog, which) -> {
                    String previousToken = token();
                    clearSession();
                    if (previousToken != null) worker.execute(() -> {
                        try { api.call("DELETE", "/auth/session", null, previousToken); }
                        catch (Exception ignored) {
                            // Local sign-out is complete. An unreachable server session expires on its own.
                        }
                    });
                }).show();
    }

    private void clearSession() {
        storage.clear();
        session = null;
        returnToLogin();
    }

    private void renewSession(Runnable retry) {
        FirebaseAuth auth = phoneAuth();
        var user = auth == null ? null : auth.getCurrentUser();
        if (user == null) {
            clearSession();
            return;
        }
        busy = true;
        report("Restoring your session…", false);
        user.getIdToken(true).addOnCompleteListener(result -> {
            if (isDestroyed()) return;
            busy = false;
            if (result.getException() instanceof FirebaseAuthInvalidUserException) {
                clearSession();
                return;
            }
            if (!result.isSuccessful() || result.getResult().getToken() == null) {
                report("Unable to restore your session. Try again when connected.", true);
                return;
            }
            request("POST", IDENTITY_SIGN_IN, object("idToken", result.getResult().getToken()), response -> {
                JSONObject renewed = ((JSONObject) response).optJSONObject("session");
                JSONObject previousAccount = session.optJSONObject("account");
                JSONObject renewedAccount = renewed == null ? null : renewed.optJSONObject("account");
                if (previousAccount == null || renewedAccount == null
                        || previousAccount.optLong("id", -1) != renewedAccount.optLong("id", -2)) {
                    clearSession();
                    return;
                }
                String renewedToken = renewed.optString("token");
                if (renewedToken.isEmpty()) throw new IllegalStateException("Missing Traders session token");
                put(session, "token", renewedToken);
                put(session, "account", renewedAccount);
                if (saveSession()) retry.run();
            }, false);
        });
    }

    private void request(String method, String path, JSONObject body, Consumer<Object> success) {
        request(method, path, body, success, true);
    }

    private void request(String method, String path, JSONObject body, Consumer<Object> success, boolean canRenew) {
        if (busy) return;
        busy = true;
        report("Working…", false);
        String token = token();
        worker.execute(() -> {
            try {
                Object result = api.call(method,path,body,token);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    report("", false);
                    try { success.accept(result); }
                    catch (RuntimeException invalid) { report("Unable to show this response. Refresh to retry.", true); }
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    if (failure instanceof TraderApi.ApiError error && error.status == 401 && token != null) {
                        if (canRenew) {
                            renewSession(() -> request(method, path, body, success, false));
                            return;
                        }
                        clearSession();
                    }
                    report(failure instanceof TraderApi.ApiError ? failure.getMessage() : "Unable to connect. Try again.", true);
                });
            }
        });
    }

    private boolean saveSession() {
        try { storage.write(session); return true; }
        catch (Exception failure) { report("Unable to save changes on this device.", true); return false; }
    }

    private void shell(String title, boolean signedIn) {
        root = column();
        root.setBackgroundColor(CANVAS);
        ViewCompat.setOnApplyWindowInsetsListener(root,(view, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            var ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom,ime.bottom));
            return insets;
        });
        LinearLayout header = column();
        header.setPadding(dp(20),dp(14),dp(20),dp(15));
        header.setBackgroundColor(0xff073725);
        header.addView(text(getString(R.string.app_name), 15, 0xffbae767, true));
        header.addView(text(title,26,WHITE,true));
        root.addView(header);
        if (signedIn) {
            LinearLayout navigation = new LinearLayout(this);
            navigation.setPadding(dp(12), dp(3), dp(12), dp(3));
            String[] tabs = {STOCK,ORDERS};
            for (String option : tabs) {
                Button control = button(option, option.equals(tab), () -> navigate(option));
                navigation.addView(control, new LinearLayout.LayoutParams(0, dp(48),1));
            }
            root.addView(navigation);
        }
        status = text("",14,MUTED,false);
        status.setPadding(dp(17),dp(8),dp(17),0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        root.addView(status);
        ScrollView scrolling = new ScrollView(this);
        scrolling.setFillViewport(true);
        body = column();
        body.setPadding(dp(14),dp(12),dp(14),dp(20));
        scrolling.addView(body);
        root.addView(scrolling, new LinearLayout.LayoutParams(-1,0,1));
        if (signedIn) {
            Button account = button("Account", false, this::showAccount);
            root.addView(account, new LinearLayout.LayoutParams(-1,dp(44)));
        }
        setContentView(root);
        ViewCompat.requestApplyInsets(root);
    }

    private void pagination(int count, Runnable reload) {
        if (page > 0) addButton(body,"Previous page",false, () -> { page--; reload.run(); });
        if (count == 50) addButton(body,"Next page",false, () -> { page++; reload.run(); });
    }

    private void report(String message, boolean error) {
        status.setText(message);
        status.setTextColor(error ? 0xffa32e25 : MUTED);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private LinearLayout column() { LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); return layout; }
    private LinearLayout card() {
        LinearLayout card = column();
        card.setPadding(dp(16),dp(14),dp(16),dp(14));
        card.setBackground(shape(WHITE,12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin = dp(12);
        body.addView(card,params);
        return card;
    }
    private android.graphics.drawable.GradientDrawable shape(int color,int radius) {
        var background = new android.graphics.drawable.GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        if (color == WHITE) background.setStroke(dp(1),STROKE);
        return background;
    }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        if (bold) view.setTypeface(null,android.graphics.Typeface.BOLD);
        return view;
    }
    private void heading(LinearLayout parent,String value) { parent.addView(text(value,19,INK,true)); }
    private void paragraph(LinearLayout parent,String value) {
        TextView view = text(value,14,MUTED,false);
        view.setPadding(0,dp(5),0,dp(6));
        parent.addView(view);
    }
    private TextView label(String value) {
        TextView label = text(value,14,INK,true);
        label.setPadding(0,dp(9),0,dp(5));
        return label;
    }
    private EditText field(LinearLayout parent, String title, String hint, int type, String value) {
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        TextView label = label(title);
        label.setLabelFor(input.getId());
        parent.addView(label);
        input.setSingleLine((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        input.setInputType(type);
        input.setHint(hint);
        input.setText(value);
        input.setTextSize(16);
        input.setTextColor(INK);
        input.setMinHeight(dp(46));
        input.setGravity(Gravity.TOP);
        input.setPadding(dp(12),dp(11),dp(12),dp(10));
        input.setBackground(shape(CANVAS,8));
        parent.addView(input,new LinearLayout.LayoutParams(-1,-2));
        return input;
    }
    private Button button(String label, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(primary ? WHITE : INK);
        button.setBackground(shape(primary ? ACCENT : WHITE,8));
        button.setOnClickListener(view -> { if (!busy) action.run(); });
        return button;
    }
    private void addButton(LinearLayout parent,String label,boolean primary,Runnable action) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1,dp(48));
        layout.topMargin = dp(8);
        parent.addView(button(label,primary,action),layout);
    }
    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    private static int textInput() { return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS; }
    private static int addressInput() { return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; }
    private static boolean wholeUnit(String unit) { return "TRACTOR".equals(unit) || "TRUCK".equals(unit); }
    private static int quantityInput(String unit) { return InputType.TYPE_CLASS_NUMBER | (wholeUnit(unit) ? 0 : InputType.TYPE_NUMBER_FLAG_DECIMAL); }
    private static String value(EditText field) { return field.getText().toString().trim(); }
    private static BigDecimal decimal(JSONObject object,String key) { return new BigDecimal(object.optString(key,"0")); }
    private static String plain(BigDecimal amount) { return amount.stripTrailingZeros().toPlainString(); }
    private static String unitLabel(String unit) {
        return switch (unit) {
            case "TON" -> "Ton";
            case "TRACTOR" -> "Tractor";
            case "TRUCK" -> "Truck";
            default -> unit;
        };
    }
    private static BigDecimal quantity(EditText field,String unit,boolean allowZero) {
        String value = value(field);
        String pattern = wholeUnit(unit) ? "[0-9]{1,9}" : "[0-9]{1,9}(\\.[0-9]{1,3})?";
        if (!value.matches(pattern)) { field.setError(wholeUnit(unit) ? "Enter a whole quantity." : "Enter up to three decimal places."); return null; }
        BigDecimal quantity = new BigDecimal(value);
        if (!allowZero && quantity.signum() == 0) { field.setError("Quantity must be greater than zero."); return null; }
        return quantity;
    }
    private static String money(BigDecimal amount) {
        NumberFormat format = NumberFormat.getCurrencyInstance(new Locale("en","IN"));
        format.setCurrency(Currency.getInstance("INR"));
        return format.format(amount);
    }
    private static JSONObject object(Object... pairs) {
        JSONObject result = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) put(result,(String) pairs[i], pairs[i + 1]);
        return result;
    }
    private static void put(JSONObject object,String key,Object value) {
        try { object.put(key,value); }
        catch (org.json.JSONException invalid) { throw new IllegalArgumentException(invalid); }
    }
}
