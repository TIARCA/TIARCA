package io.mrarm.irc;

import android.app.Activity;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.textfield.TextInputLayout;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.security.PrivateKey;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import io.mrarm.chatlib.dto.ChannelList;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.config.ClientCertificateManager;
import io.mrarm.irc.config.IdentitySettings;
import io.mrarm.irc.config.ServerCertificateManager;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.util.AppExecutors;
import io.mrarm.irc.util.ExpandIconStateHelper;
import io.mrarm.irc.util.PEMParser;
import io.mrarm.irc.util.SimpleTextWatcher;
import io.mrarm.irc.view.AutoRunCommandListEditText;
import io.mrarm.irc.view.ChipsEditText;
import io.mrarm.irc.view.StaticLabelTextInputLayout;

public class EditServerActivity extends ThemedActivity {

    private static final String TAG = "EditServerActivity";

    public static final String RESULT_ACTION = "io.mrarm.irc.EDIT_SERVER_RESULT_ACTION";

    public static String ARG_SERVER_UUID = "server_uuid";
    public static String ARG_COPY = "copy";
    public static String ARG_NAME = "server_name";
    public static String ARG_NETWORK = "server_network";
    public static String ARG_ADDRESS = "server_address";
    public static String ARG_ADDRESSES = "server_addresses";
    public static String ARG_PORT = "server_port";
    public static String ARG_SSL = "server_ssl";
    public static String ARG_AUTOJOIN_CHANNELS = "server_autojoin_channels";

    private ServerConfigData mEditServer;
    private boolean mIsNewServer;
    private EditText mServerName;
    private EditText mServerNetwork;
    private TextInputLayout mServerNameCtr;
    private ChipsEditText mServerAddress;
    private TextInputLayout mServerAddressCtr;
    private EditText mServerPort;
    private TextInputLayout mServerPortCtr;
    private CheckBox mServerSSL;
    private View mServerSSLCertsButton;
    private TextView mServerSSLCertsLbl;
    private ResettablePasswordHelper mServerPass;
    private Spinner mServerAuthMode;
    private EditText mServerAuthUser;
    private TextInputLayout mServerAuthUserCtr;
    private View mServerAuthSASLExt;
    private CheckBox mServerClientCertificateEnabled;
    private TextView mServerAuthSASLExtFP;
    private View mServerAuthSASLExtImportButton;
    private View mServerAuthSASLExtCreateButton;
    private View mServerAuthPassMainCtr;
    private ResettablePasswordHelper mServerAuthPass;
    private ChipsEditText mServerNick;
    private EditText mServerUser;
    private EditText mServerRealname;
    private ChipsEditText mServerChannels;
    private CheckBox mServerRejoinChannels;
    private CheckBox mServerHideJoinPartMessages;
    private AutoRunCommandListEditText mServerCommands;
    private Spinner mServerEncoding;

    private View mServerUserExpandIcon;
    private View mServerUserExpandContent;

    // Simplified controls are used only while creating a genuinely new server. Existing-server
    // editing (including Copy) keeps the established advanced UI and password-preservation logic.
    private View mSimpleOnboarding;
    private CheckBox mSimpleAuthCheckbox;
    private TextInputLayout mSimpleAuthUserCtr;
    private EditText mSimpleAuthUser;
    private TextInputLayout mSimpleAuthPassCtr;
    private EditText mSimpleAuthPass;
    private ChipsEditText mSimpleChannels;
    private View mSimpleChannelListButton;
    private boolean mSyncingSimpleAuth;
    private boolean mSyncingSimpleAuthUser;
    private boolean mSimpleAuthUserTouched;

    private String[] mServerEncodingValues;

    private X509Certificate mServerCert = null;
    private byte[] mServerPrivKey = null;
    private String mServerPrivKeyType;
    private String mServerKeyStoreAlias;
    /** Newly generated key not yet saved to server configuration. */
    private String mPendingKeyStoreAlias;
    private ActivityResultLauncher<Intent> mSaslCertificateLauncher;
    private ActivityResultLauncher<Intent> mChannelListPickerLauncher;
    private TemporaryChannelListConnection mTemporaryChannelListConnection;
    private AlertDialog mChannelListProgressDialog;

    public static Intent getLaunchIntent(Context context, ServerConfigData data, boolean copy) {
        Intent intent = new Intent(context, EditServerActivity.class);
        Bundle args = new Bundle();
        args.putString(ARG_SERVER_UUID, data.uuid.toString());
        if (copy)
            args.putBoolean(ARG_COPY, true);
        intent.putExtras(args);
        return intent;
    }

    public static Intent getLaunchIntent(Context context, ServerConfigData data) {
        return getLaunchIntent(context, data, false);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mSaslCertificateLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result ->
                        importSaslCertificate(result.getData()));
        mChannelListPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null)
                        return;
                    ArrayList<String> selected = result.getData().getStringArrayListExtra(
                            ChannelListActivity.RESULT_SELECTED_CHANNELS);
                    if (selected != null)
                        mergeSelectedChannels(selected);
                });

        String uuidString = getIntent().getStringExtra(ARG_SERVER_UUID);
        if (uuidString != null)
            mEditServer = ServerConfigManager.getInstance(this).findServer(UUID.fromString(uuidString));
        mIsNewServer = mEditServer == null;

        setContentView(R.layout.activity_edit_server);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        ViewGroup content = findViewById(android.R.id.content);
        View form = content.getChildAt(0);
        int formPaddingLeft = form.getPaddingLeft();
        int formPaddingTop = form.getPaddingTop();
        int formPaddingRight = form.getPaddingRight();
        int formPaddingBottom = form.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(form, (view, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            view.setPadding(formPaddingLeft, formPaddingTop, formPaddingRight,
                    formPaddingBottom + Math.max(systemBars.bottom, ime.bottom));
            return insets;
        });
        ViewCompat.requestApplyInsets(form);

        mServerName = findViewById(R.id.server_name);
        mServerNetwork = findViewById(R.id.server_network);
        mServerNameCtr = findViewById(R.id.server_name_ctr);
        mServerAddress = findViewById(R.id.server_address_name);
        mServerAddressCtr = findViewById(R.id.server_address_name_ctr);
        mServerPort = findViewById(R.id.server_address_port);
        mServerPortCtr = findViewById(R.id.server_address_port_ctr);
        mServerSSL = findViewById(R.id.server_ssl_checkbox);
        mServerSSLCertsButton = findViewById(R.id.server_ssl_certs);
        mServerSSLCertsLbl = findViewById(R.id.server_ssl_cert_lbl);
        mServerPass = new ResettablePasswordHelper(
                findViewById(R.id.server_password_ctr),
                findViewById(R.id.server_password),
                findViewById(R.id.server_password_reset));
        mServerAuthMode = findViewById(R.id.server_auth_mode);
        mServerAuthUser = findViewById(R.id.server_auth_username);
        mServerAuthUserCtr = findViewById(R.id.server_auth_username_ctr);
        mServerAuthPassMainCtr = findViewById(R.id.server_auth_password_main_ctr);
        mServerAuthPass = new ResettablePasswordHelper(
                findViewById(R.id.server_auth_password_ctr),
                findViewById(R.id.server_auth_password),
                findViewById(R.id.server_auth_password_reset));
        mServerAuthSASLExt = findViewById(R.id.server_sasl_ext_main_ctr);
        mServerClientCertificateEnabled = findViewById(R.id.server_client_certificate_enabled);
        mServerAuthSASLExtFP = findViewById(R.id.server_sasl_ext_fp);
        mServerAuthSASLExtImportButton = findViewById(R.id.server_sasl_ext_import);
        mServerAuthSASLExtCreateButton = findViewById(R.id.server_sasl_ext_create);
        mServerClientCertificateEnabled.setOnCheckedChangeListener((button, checked) ->
                updateClientCertificateVisibility());
        findViewById(R.id.server_client_certificate_help).setOnClickListener(v ->
                showCertificateRegistrationGuide());
        mServerNick = findViewById(R.id.server_nick);
        mServerUser = findViewById(R.id.server_user);
        mServerRealname = findViewById(R.id.server_realname);
        mServerChannels = findViewById(R.id.server_channels);
        mServerRejoinChannels = findViewById(R.id.server_rejoin_channels);
        mServerHideJoinPartMessages = findViewById(R.id.server_hide_join_part_messages);
        mServerCommands = findViewById(R.id.server_commands);
        mServerEncoding = findViewById(R.id.server_encoding);

        TextInputLayout serverUserCtr = findViewById(R.id.server_user_ctr);
        serverUserCtr.setHint(R.string.server_ident);

        if (mIsNewServer)
            setupSimpleOnboarding();

        View advancedToggle = findViewById(R.id.server_advanced_toggle);
        View[] advancedSections;
        if (mIsNewServer) {
            // New-server auto-join channels live in the simplified block. Do not reveal the old
            // duplicate channel editor when Advanced is expanded.
            advancedSections = new View[] {
                    findViewById(R.id.server_ssl_section), findViewById(R.id.server_ssl_certs),
                    findViewById(R.id.server_auth_section),
                    findViewById(R.id.server_commands_section), findViewById(R.id.server_encoding_section)
            };
        } else {
            advancedSections = new View[] {
                    findViewById(R.id.server_ssl_section), findViewById(R.id.server_ssl_certs),
                    findViewById(R.id.server_auth_section), findViewById(R.id.server_channels_section),
                    findViewById(R.id.server_commands_section), findViewById(R.id.server_encoding_section)
            };
        }
        advancedToggle.setOnClickListener(view -> {
            boolean show = advancedSections[0].getVisibility() != View.VISIBLE;
            for (View section : advancedSections)
                section.setVisibility(show ? View.VISIBLE : View.GONE);
            ((TextView) advancedToggle).setText(show ? R.string.server_hide_advanced :
                    R.string.server_show_advanced);
        });

        mServerUserExpandIcon = findViewById(R.id.server_user_expand);
        mServerUserExpandContent = findViewById(R.id.server_user_expand_content);
        mServerUserExpandIcon.setOnClickListener((View view) -> {
            mServerUserExpandContent.setVisibility(
                    mServerUserExpandContent.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            ExpandIconStateHelper.animateSetExpanded(mServerUserExpandIcon,
                    mServerUserExpandContent.getVisibility() == View.VISIBLE);
        });
        mServerUser.setEnabled(IdentitySettings.isCustomUsernameEnabled(this));

        mServerName.addTextChangedListener(new SimpleTextWatcher(
                (Editable s) -> mServerNameCtr.setErrorEnabled(false)));
        mServerPort.addTextChangedListener(new SimpleTextWatcher(
                (Editable s) -> mServerPortCtr.setErrorEnabled(false)));
        if (mIsNewServer) {
            mServerNick.addTextChangedListener(new SimpleTextWatcher(
                    (Editable s) -> updateSimpleAuthUsernameFromNick()));
        }

        mServerSSLCertsButton.setOnClickListener((View v) -> {
            Intent intent = new Intent(EditServerActivity.this, CertificateManagerActivity.class);
            intent.putExtra(CertificateManagerActivity.ARG_SERVER_UUID, mEditServer.uuid.toString());
            startActivity(intent);
        });

        ArrayAdapter<CharSequence> spinnerAdapter = new ArrayAdapter<>(this,
                R.layout.simple_spinner_item, android.R.id.text1,
                getResources().getTextArray(R.array.server_auth_modes));
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mServerAuthMode.setAdapter(spinnerAdapter);
        mServerAuthMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (mIsNewServer) {
                    // PLAIN credentials stay in the simple block. Advanced only chooses a mode.
                    mServerAuthUserCtr.setVisibility(View.GONE);
                    mServerAuthPassMainCtr.setVisibility(View.GONE);
                    updateClientCertificateVisibility();
                    syncSimpleAuthFromMode(position);
                    return;
                }
                if (position == 0) {
                    mServerAuthUserCtr.setVisibility(View.GONE);
                    mServerAuthPassMainCtr.setVisibility(View.GONE);
                } else if (position == 1) {
                    mServerAuthUserCtr.setVisibility(View.VISIBLE);
                    mServerAuthPassMainCtr.setVisibility(View.VISIBLE);
                } else if (position == 2) {
                    mServerAuthUserCtr.setVisibility(View.GONE);
                    mServerAuthPassMainCtr.setVisibility(View.GONE);
                }
                updateClientCertificateVisibility();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        mServerAuthSASLExtImportButton.setOnClickListener((View v) -> {
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            mSaslCertificateLauncher.launch(intent);
        });
        mServerAuthSASLExtCreateButton.setOnClickListener((View v) -> {
            if (mServerCert != null) {
                new AlertDialog.Builder(this)
                        .setMessage(R.string.server_client_certificate_generate_confirm)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> generateCert())
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            } else {
                generateCert();
            }
        });

        mServerEncodingValues = getResources().getStringArray(R.array.encodings_values);
        ArrayAdapter<CharSequence> encodingAdapter = new ArrayAdapter<>(this,
                R.layout.simple_spinner_item, android.R.id.text1,
                getResources().getTextArray(R.array.encodings_display));
        encodingAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mServerEncoding.setAdapter(encodingAdapter);

        mServerPort.setText(String.valueOf(getDefaultPort(mServerSSL.isEnabled())));
        mServerSSL.setOnCheckedChangeListener((CompoundButton buttonView, boolean isChecked) -> {
            if (String.valueOf(getDefaultPort(!isChecked)).equals(mServerPort.getText().toString()))
                mServerPort.setText(String.valueOf(getDefaultPort(isChecked)));
        });

        if (mEditServer != null) {
            mServerName.setText(mEditServer.name);
            mServerNetwork.setText(mEditServer.network);
            mServerAddress.setItems(mEditServer.getConnectionAddresses());
            mServerSSL.setChecked(mEditServer.ssl);
            mServerPort.setText(String.valueOf(mEditServer.port));
            mServerRejoinChannels.setChecked(mEditServer.rejoinChannels);
            mServerHideJoinPartMessages.setChecked(mEditServer.shouldHideJoinPartMessages());

            if (mEditServer.pass != null)
                mServerPass.setHasProtectedPassword(mEditServer.pass);

            if (mEditServer.authPass != null) {
                mServerAuthPass.setHasProtectedPassword(mEditServer.authPass);
                mServerAuthUser.setText(mEditServer.authUser);
            }
            mServerCert = mEditServer.getAuthCert();
            mServerPrivKey = mEditServer.authCertPrivKey;
            mServerPrivKeyType = mEditServer.authCertPrivKeyType;
            mServerKeyStoreAlias = mEditServer.authCertKeyStoreAlias;
            mServerClientCertificateEnabled.setChecked(mEditServer.shouldPresentClientCertificate());
            refreshCertificateSummary();
            if (mEditServer.authMode != null) {
                switch (mEditServer.authMode) {
                    case ServerConfigData.AUTH_SASL:
                        mServerAuthMode.setSelection(1);
                        break;
                    case ServerConfigData.AUTH_SASL_EXTERNAL:
                        mServerAuthMode.setSelection(2);
                        break;
                    default:
                        mServerAuthMode.setSelection(0);
                        break;
                }
            }

            if (mEditServer.autojoinChannels != null)
                mServerChannels.setItems(mEditServer.autojoinChannels);

            if (mEditServer.nicks != null)
                mServerNick.setItems(mEditServer.nicks);
            if (mEditServer.user != null || mEditServer.realname != null) {
                mServerUser.setText(mEditServer.user);
                mServerRealname.setText(mEditServer.realname);
                mServerUserExpandContent.setVisibility(View.VISIBLE);
                ExpandIconStateHelper.setExpanded(mServerUserExpandIcon, true);
            }
            if (mEditServer.execCommandsConnected != null
                    && mEditServer.execCommandsConnected.size() > 0) {
                StringBuilder b = new StringBuilder();
                for (String cmd : mEditServer.execCommandsConnected) {
                    if (b.length() > 0)
                        b.append('\n');
                    b.append(cmd);
                }
                mServerCommands.setText(b.toString());
            }
            mServerEncoding.setSelection(0);
            for (int i = 0; i < mServerEncodingValues.length; i++) {
                if (mServerEncodingValues[i].equals(mEditServer.charset))
                    mServerEncoding.setSelection(i);
            }
            if (getIntent().getBooleanExtra(ARG_COPY, false)) {
                mEditServer = null;
                getSupportActionBar().setTitle(R.string.add_server);
                mServerSSLCertsButton.setVisibility(View.GONE);
            }
        } else {
            getSupportActionBar().setTitle(R.string.add_server);
            mServerSSLCertsButton.setVisibility(View.GONE);
            mServerHideJoinPartMessages.setChecked(true);
            String[] defaultNicks = AppSettings.getDefaultNicks();
            if (IdentitySettings.hasNickname(defaultNicks))
                mServerNick.setItems(Arrays.asList(defaultNicks));

            String prefillName = getIntent().getStringExtra(ARG_NAME);
            if (prefillName != null)
                mServerName.setText(prefillName);
            String prefillNetwork=getIntent().getStringExtra(ARG_NETWORK);
            if(prefillNetwork!=null)mServerNetwork.setText(prefillNetwork);
            String prefillAddress = getIntent().getStringExtra(ARG_ADDRESS);
            if (prefillAddress != null)
                mServerAddress.setItems(Arrays.asList(prefillAddress));
            ArrayList<String> prefillAddresses = getIntent().getStringArrayListExtra(ARG_ADDRESSES);
            if (prefillAddresses != null && !prefillAddresses.isEmpty())
                mServerAddress.setItems(prefillAddresses);
            int prefillPort = getIntent().getIntExtra(ARG_PORT, -1);
            if (prefillPort != -1)
                mServerPort.setText(String.valueOf(prefillPort));
            if (getIntent().hasExtra(ARG_SSL))
                mServerSSL.setChecked(getIntent().getBooleanExtra(ARG_SSL, false));
            ArrayList<String> prefillAutojoinChannels =
                    getIntent().getStringArrayListExtra(ARG_AUTOJOIN_CHANNELS);
            if (mIsNewServer) {
                if (prefillAutojoinChannels != null && !prefillAutojoinChannels.isEmpty()) {
                    mSimpleChannels.setItems(prefillAutojoinChannels);
                } else {
                    // This is an editable starter, not a committed auto-join entry. Saving filters
                    // a lone "#" out if the user never types a channel name.
                    mSimpleChannels.setText("#");
                    mSimpleChannels.setSelection(mSimpleChannels.length());
                }
            } else if (prefillAutojoinChannels != null) {
                mServerChannels.setItems(prefillAutojoinChannels);
            }
        }
    }

    private void setupSimpleOnboarding() {
        ViewGroup root = (ViewGroup) findViewById(R.id.server_user_expand_content).getParent();
        mSimpleOnboarding = getLayoutInflater().inflate(
                R.layout.server_onboarding_basic, root, false);
        int insertAt = root.indexOfChild(findViewById(R.id.server_user_expand_content)) + 1;
        root.addView(mSimpleOnboarding, insertAt);

        mSimpleAuthCheckbox = mSimpleOnboarding.findViewById(R.id.server_simple_auth_checkbox);
        mSimpleAuthUserCtr = mSimpleOnboarding.findViewById(R.id.server_simple_auth_username_ctr);
        mSimpleAuthUser = mSimpleOnboarding.findViewById(R.id.server_simple_auth_username);
        mSimpleAuthPassCtr = mSimpleOnboarding.findViewById(R.id.server_simple_auth_password_ctr);
        mSimpleAuthPass = mSimpleOnboarding.findViewById(R.id.server_simple_auth_password);
        mSimpleChannels = mSimpleOnboarding.findViewById(R.id.server_simple_channels);
        mSimpleChannelListButton = mSimpleOnboarding.findViewById(R.id.server_simple_channel_list);

        mSimpleAuthCheckbox.setOnCheckedChangeListener((button, checked) -> {
            setSimpleAuthFieldsVisible(checked);
            if (mSyncingSimpleAuth)
                return;
            mSyncingSimpleAuth = true;
            mServerAuthMode.setSelection(checked ? 1 : 0);
            mSyncingSimpleAuth = false;
            if (checked)
                updateSimpleAuthUsernameFromNick();
        });
        mSimpleAuthUser.addTextChangedListener(new SimpleTextWatcher(s -> {
            if (!mSyncingSimpleAuthUser)
                mSimpleAuthUserTouched = true;
            mSimpleAuthUserCtr.setErrorEnabled(false);
        }));
        mSimpleAuthPass.addTextChangedListener(new SimpleTextWatcher(s ->
                mSimpleAuthPassCtr.setErrorEnabled(false)));
        mSimpleChannelListButton.setOnClickListener(view -> startTemporaryChannelList());
    }

    private void syncSimpleAuthFromMode(int position) {
        if (!mIsNewServer || mSimpleAuthCheckbox == null)
            return;
        mSyncingSimpleAuth = true;
        boolean plain = position == 1;
        mSimpleAuthCheckbox.setChecked(plain);
        setSimpleAuthFieldsVisible(plain);
        mSyncingSimpleAuth = false;
        if (plain)
            updateSimpleAuthUsernameFromNick();
    }

    private void setSimpleAuthFieldsVisible(boolean visible) {
        if (mSimpleAuthUserCtr == null)
            return;
        mSimpleAuthUserCtr.setVisibility(visible ? View.VISIBLE : View.GONE);
        mSimpleAuthPassCtr.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void updateSimpleAuthUsernameFromNick() {
        if (!mIsNewServer || mSimpleAuthCheckbox == null ||
                !mSimpleAuthCheckbox.isChecked() || mSimpleAuthUserTouched)
            return;
        String[] nicks = mServerNick.getItems();
        if (!IdentitySettings.hasNickname(nicks) &&
                !IdentitySettings.hasNickname(AppSettings.getDefaultNicks()))
            return;
        nicks = IdentitySettings.resolveNewServerNicknames(nicks, AppSettings.getDefaultNicks());
        String nick = nicks.length > 0 ? nicks[0].trim() : "";
        if (nick.isEmpty())
            return;
        mSyncingSimpleAuthUser = true;
        mSimpleAuthUser.setText(nick);
        mSimpleAuthUser.setSelection(mSimpleAuthUser.length());
        mSyncingSimpleAuthUser = false;
    }

    private boolean validate() {
        boolean succeeded = true;

        String newServerName = mServerName.getText().toString();
        if (mServerName.getText().length() == 0) {
            mServerNameCtr.setError(getString(R.string.server_error_name_empty));
            mServerName.requestFocus();
            succeeded = false;
        }
        for (ServerConfigData data : ServerConfigManager.getInstance(this).getServers()) {
            if (data != mEditServer && data.name.equals(newServerName)) {
                mServerNameCtr.setError(getString(R.string.server_error_name_collision));
                mServerName.requestFocus();
                succeeded = false;
            }
        }
        if (mServerAddress.getItems().length == 0) {
            mServerAddressCtr.setError(getString(R.string.server_error_invalid_address));
            if (succeeded)
                mServerAddress.requestFocus();
            succeeded = false;
        }
        try {
            Integer.parseInt(mServerPort.getText().toString());
        } catch (NumberFormatException e) {
            mServerPortCtr.setError(getString(R.string.server_error_invalid_port));
            if (succeeded)
                mServerPort.requestFocus();
            succeeded = false;
        }

        if (!validateClientCertificateSelection())
            succeeded = false;
        return succeeded;
    }

    private boolean validateTemporaryConnection() {
        if (mServerAddress.getItems().length == 0) {
            findViewById(R.id.server_ssl_section).setVisibility(View.VISIBLE);
            mServerAddressCtr.setError(getString(R.string.server_error_invalid_address));
            mServerAddress.requestFocus();
            return false;
        }
        try {
            Integer.parseInt(mServerPort.getText().toString());
        } catch (NumberFormatException e) {
            findViewById(R.id.server_ssl_section).setVisibility(View.VISIBLE);
            mServerPortCtr.setError(getString(R.string.server_error_invalid_port));
            mServerPort.requestFocus();
            return false;
        }
        if (!IdentitySettings.hasNickname(mServerNick.getItems())) {
            Toast.makeText(this, R.string.connection_error_no_nick, Toast.LENGTH_SHORT).show();
            mServerNick.requestFocus();
            return false;
        }
        if (mServerAuthMode.getSelectedItemPosition() == 1 && mIsNewServer) {
            boolean valid = true;
            if (TextUtils.isEmpty(mSimpleAuthUser.getText())) {
                mSimpleAuthUserCtr.setError(getString(R.string.server_auth_username_required));
                valid = false;
            }
            if (TextUtils.isEmpty(mSimpleAuthPass.getText())) {
                mSimpleAuthPassCtr.setError(getString(R.string.server_auth_password_required));
                valid = false;
            }
            if (!valid)
                return false;
        }
        return validateClientCertificateSelection();
    }

    private ServerConfigData buildTemporaryServerConfig() {
        ServerConfigData data = new ServerConfigData();
        data.uuid = UUID.randomUUID();
        data.name = mServerName.getText().toString();
        data.setConnectionAddresses(Arrays.asList(mServerAddress.getItems()));
        data.port = Integer.parseInt(mServerPort.getText().toString());
        data.ssl = mServerSSL.isChecked();
        data.charset = mServerEncodingValues[mServerEncoding.getSelectedItemPosition()];
        data.pass = nullifyIfEmpty(mServerPass.getPassword());
        data.nicks = Arrays.asList(mServerNick.getItems());
        if (IdentitySettings.isCustomUsernameEnabled(this))
            data.user = nullifyIfEmpty(mServerUser.getText().toString());
        data.realname = nullifyIfEmpty(mServerRealname.getText().toString());

        int authMode = mServerAuthMode.getSelectedItemPosition();
        if (authMode == 1) {
            data.authMode = ServerConfigData.AUTH_SASL;
            if (mIsNewServer) {
                data.authUser = nullifyIfEmpty(mSimpleAuthUser.getText().toString());
                data.authPass = nullifyIfEmpty(mSimpleAuthPass.getText().toString());
            } else {
                data.authUser = nullifyIfEmpty(mServerAuthUser.getText().toString());
                data.authPass = nullifyIfEmpty(mServerAuthPass.getPassword());
            }
        } else if (authMode == 2) {
            data.authMode = ServerConfigData.AUTH_SASL_EXTERNAL;
        }
        data.presentClientCertificate = mServerClientCertificateEnabled.isChecked();
        copySelectedCertificate(data);
        return data;
    }

    private void startTemporaryChannelList() {
        if (!validateTemporaryConnection())
            return;
        if (mTemporaryChannelListConnection != null)
            mTemporaryChannelListConnection.cancel();

        ProgressBar progress = new ProgressBar(this);
        int padding = Math.round(16 * getResources().getDisplayMetrics().density);
        progress.setPadding(padding, padding, padding, padding);
        mChannelListProgressDialog = new AlertDialog.Builder(this)
                .setMessage(R.string.server_channel_list_connecting)
                .setView(progress)
                .setNegativeButton(R.string.action_cancel, (dialog, which) -> {
                    if (mTemporaryChannelListConnection != null)
                        mTemporaryChannelListConnection.cancel();
                    mTemporaryChannelListConnection = null;
                })
                .setOnCancelListener(dialog -> {
                    if (mTemporaryChannelListConnection != null)
                        mTemporaryChannelListConnection.cancel();
                    mTemporaryChannelListConnection = null;
                })
                .show();

        mTemporaryChannelListConnection = new TemporaryChannelListConnection(
                this, buildTemporaryServerConfig());
        mTemporaryChannelListConnection.start(new TemporaryChannelListConnection.Callback() {
            @Override
            public void onSuccess(List<ChannelList.Entry> entries) {
                runOnUiThread(() -> {
                    mTemporaryChannelListConnection = null;
                    dismissChannelListProgress();
                    if (isFinishing() || isDestroyed())
                        return;
                    if (entries == null || entries.isEmpty()) {
                        Toast.makeText(EditServerActivity.this,
                                R.string.server_channel_list_empty, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    mChannelListPickerLauncher.launch(
                            ChannelListActivity.getPickerIntent(EditServerActivity.this, entries));
                });
            }

            @Override
            public void onError(Exception error) {
                Log.w(TAG, "Temporary LIST connection failed", error);
                runOnUiThread(() -> {
                    mTemporaryChannelListConnection = null;
                    dismissChannelListProgress();
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(EditServerActivity.this,
                                R.string.server_channel_list_connection_error,
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void dismissChannelListProgress() {
        if (mChannelListProgressDialog != null) {
            mChannelListProgressDialog.dismiss();
            mChannelListProgressDialog = null;
        }
    }

    private void mergeSelectedChannels(List<String> selected) {
        if (!mIsNewServer || mSimpleChannels == null || selected == null || selected.isEmpty())
            return;
        ArrayList<String> merged = new ArrayList<>();
        for (String existing : mSimpleChannels.getItems()) {
            if (existing == null)
                continue;
            String value = existing.trim();
            if (value.isEmpty() || value.equals("#"))
                continue;
            addChannelIfMissing(merged, value);
        }
        for (String channel : selected) {
            if (channel != null && !channel.trim().isEmpty())
                addChannelIfMissing(merged, channel.trim());
        }
        mSimpleChannels.setItems(merged);
    }

    private static void addChannelIfMissing(List<String> channels, String candidate) {
        for (String channel : channels) {
            if (channel.equalsIgnoreCase(candidate))
                return;
        }
        channels.add(candidate);
    }

    private List<String> getNewServerAutojoinChannels() {
        ArrayList<String> channels = new ArrayList<>();
        if (mSimpleChannels == null)
            return channels;
        for (String raw : mSimpleChannels.getItems()) {
            if (raw == null)
                continue;
            String channel = raw.trim();
            if (channel.isEmpty() || channel.equals("#"))
                continue;
            addChannelIfMissing(channels, channel);
        }
        return channels;
    }

    private boolean save() {
        if (!validate())
            return false;
        boolean addConnection = false;
        if (mEditServer == null) {
            mEditServer = new ServerConfigData();
            mEditServer.uuid = UUID.randomUUID();
        } else {
            ServerConnectionInfo conn = ServerConnectionManager.getInstance(this)
                    .getConnection(mEditServer.uuid);
            if (conn != null) {
                conn.disconnect();
                ServerConnectionManager.getInstance(this).removeConnection(conn);
                addConnection = true;
            }
        }
        mEditServer.name = mServerName.getText().toString();
        String identityNetwork=mServerNetwork.getText().toString().trim();
        mEditServer.network=identityNetwork.isEmpty()?null:identityNetwork;
        mEditServer.setConnectionAddresses(Arrays.asList(mServerAddress.getItems()));
        mEditServer.port = Integer.parseInt(mServerPort.getText().toString());
        mEditServer.ssl = mServerSSL.isChecked();
        String[] nicks = mServerNick.getItems();
        if (mIsNewServer)
            mEditServer.nicks = Arrays.asList(IdentitySettings.resolveNewServerNicknames(
                    nicks, AppSettings.getDefaultNicks()));
        else if (IdentitySettings.hasNickname(nicks))
            mEditServer.nicks = Arrays.asList(nicks);
        else
            mEditServer.nicks = Arrays.asList(IdentitySettings.createAutomaticIdentity());
        if (IdentitySettings.isCustomUsernameEnabled(this))
            mEditServer.user = nullifyIfEmpty(mServerUser.getText().toString());
        mEditServer.realname = nullifyIfEmpty(mServerRealname.getText().toString());
        mEditServer.pass = nullifyIfEmpty(mServerPass.getPassword());
        int authModeInt = mServerAuthMode.getSelectedItemPosition();
        // Keep certificate material when switching between PLAIN and EXTERNAL.
        // The client certificate can be presented over TLS independently of SASL.
        mEditServer.presentClientCertificate = mServerClientCertificateEnabled.isChecked();
        copySelectedCertificate(mEditServer);
        if (authModeInt == 1) {
            mEditServer.authMode = ServerConfigData.AUTH_SASL;
            if (mIsNewServer) {
                mEditServer.authUser = mSimpleAuthUser.getText().toString();
                mEditServer.authPass = nullifyIfEmpty(mSimpleAuthPass.getText().toString());
            } else {
                mEditServer.authUser = mServerAuthUser.getText().toString();
                mEditServer.authPass = nullifyIfEmpty(mServerAuthPass.getPassword());
            }
        } else if (authModeInt == 2) {
            mEditServer.authMode = ServerConfigData.AUTH_SASL_EXTERNAL;
            mEditServer.authUser = null;
            mEditServer.authPass = null;
        } else {
            mEditServer.authMode = null;
            mEditServer.authUser = null;
            mEditServer.authPass = null;
        }
        mEditServer.autojoinChannels = mIsNewServer
                ? getNewServerAutojoinChannels() : Arrays.asList(mServerChannels.getItems());
        mEditServer.rejoinChannels = mServerRejoinChannels.isChecked();
        mEditServer.hideJoinPartMessages = mServerHideJoinPartMessages.isChecked();
        mEditServer.execCommandsConnected = mServerCommands.getText().length() > 0
                ? Arrays.asList(mServerCommands.getTextWithPasswords().split("\n")) : null;
        mEditServer.charset = mServerEncodingValues[mServerEncoding.getSelectedItemPosition()];
        try {
            ServerConfigManager.getInstance(this).saveServer(mEditServer);
        } catch (IOException e) {
            Log.e(TAG, "Failed to save server info");
            e.printStackTrace();

            Toast.makeText(this, R.string.server_save_error, Toast.LENGTH_SHORT).show();
            return false;
        }
        if (addConnection)
            ServerConnectionManager.getInstance(this).tryCreateConnection(mEditServer, this);
        // The selected protected key now belongs to persisted configuration.
        if (mServerKeyStoreAlias != null &&
                mServerKeyStoreAlias.equals(mPendingKeyStoreAlias))
            mPendingKeyStoreAlias = null;
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mEditServer != null) {
            List<String> aliases = ServerCertificateManager.get(this, mEditServer.uuid)
                    .getCertificateAliases();
            int count = aliases != null ? aliases.size() : 0;
            mServerSSLCertsLbl.setText(getResources().getQuantityString(
                    R.plurals.server_manage_custom_certs_text, count, count));
        }
    }

    @Override
    protected void onDestroy() {
        if (mTemporaryChannelListConnection != null) {
            mTemporaryChannelListConnection.cancel();
            mTemporaryChannelListConnection = null;
        }
        dismissChannelListProgress();
        discardPendingProtectedKey();
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_edit_only_done, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_done || id == android.R.id.home) {
            if (id == R.id.action_done) {
                mServerAddress.clearFocus();
                mServerNick.clearFocus();
                if (mIsNewServer && mSimpleChannels != null)
                    mSimpleChannels.clearFocus();
                else
                    mServerChannels.clearFocus();
                if (!save())
                    return true;

                Intent result = new Intent(RESULT_ACTION);
                result.putExtra(ARG_SERVER_UUID, mEditServer.uuid.toString());
                setResult(Activity.RESULT_OK, result);
            }

            InputMethodManager manager = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            manager.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(),
                    InputMethodManager.HIDE_NOT_ALWAYS);

            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void importSaslCertificate(Intent data) {
        if (data != null && data.getData() != null) {
            Uri uri = data.getData();
            X509Certificate cert = null;
            PrivateKey privKey = null;
            int errorResId = -1;
            try {
                List<Object> objects;
                try (ParcelFileDescriptor desc = getContentResolver().openFileDescriptor(uri, "r")) {
                    if (desc == null)
                        throw new IOException();
                    try (BufferedReader reader = new BufferedReader(
                            new FileReader(desc.getFileDescriptor()))) {
                        objects = PEMParser.parse(reader);
                    }
                }
                for (Object o : objects) {
                    if (o instanceof X509Certificate) {
                        if (cert != null) {
                            errorResId = R.string.error_cert_already_present;
                            break;
                        }
                        cert = (X509Certificate) o;
                    }
                    if (o instanceof PrivateKey) {
                        if (privKey != null) {
                            errorResId = R.string.error_privkey_already_present;
                            break;
                        }
                        privKey = (PrivateKey) o;
                    }
                }
                if (privKey == null || cert == null)
                    errorResId = R.string.error_cert_or_privkey_missing;
                if (errorResId == -1) {
                    try {
                        if (!ClientCertificateManager.keyMatchesCertificate(cert, privKey))
                            errorResId = R.string.server_client_certificate_import_mismatch;
                    } catch (java.security.GeneralSecurityException e) {
                        errorResId = R.string.server_client_certificate_import_mismatch;
                    }
                }
            } catch (IOException e) {
                errorResId = R.string.error_file_open;
                e.printStackTrace();
            }
            if (errorResId == -1) {
                mServerCert = cert;
                mServerPrivKey = privKey.getEncoded();
                mServerPrivKeyType = privKey.getAlgorithm();
                discardPendingProtectedKey();
                mServerKeyStoreAlias = null;
                mServerClientCertificateEnabled.setChecked(true);
                refreshCertificateSummary();
            } else {
                new AlertDialog.Builder(this)
                        .setTitle(R.string.error_generic)
                        .setMessage(errorResId)
                        .show();
            }
        }
    }

    private static int getDefaultPort(boolean sslEnabled) {
        return sslEnabled ? 6697 : 6667;
    }

    private void updateClientCertificateVisibility() {
        boolean requiredForSasl = mServerAuthMode.getSelectedItemPosition() == 2;
        if (requiredForSasl && !mServerClientCertificateEnabled.isChecked())
            mServerClientCertificateEnabled.setChecked(true);
        mServerClientCertificateEnabled.setEnabled(!requiredForSasl);
        mServerAuthSASLExt.setVisibility(
                requiredForSasl || mServerClientCertificateEnabled.isChecked()
                        ? View.VISIBLE : View.GONE);
    }

    private boolean isClientCertificateUsable() {
        if (mServerCert == null)
            return false;
        if (mServerKeyStoreAlias == null)
            return mServerPrivKey != null && mServerPrivKey.length > 0;
        try {
            return ClientCertificateManager.getPrivateKey(mServerKeyStoreAlias) != null;
        } catch (java.security.GeneralSecurityException e) {
            Log.w(TAG, "Client certificate key unavailable in Android Keystore", e);
            return false;
        }
    }

    private boolean validateClientCertificateSelection() {
        boolean needsCertificate = mServerAuthMode.getSelectedItemPosition() == 2 ||
                mServerClientCertificateEnabled.isChecked();
        if (!needsCertificate)
            return true;
        if (!mServerSSL.isChecked()) {
            Toast.makeText(this, R.string.server_client_certificate_tls_required,
                    Toast.LENGTH_LONG).show();
            return false;
        }
        if (!isClientCertificateUsable()) {
            Toast.makeText(this, R.string.server_client_certificate_select_first,
                    Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private void copySelectedCertificate(ServerConfigData target) {
        try {
            target.authCertData = mServerCert == null ? null : mServerCert.getEncoded();
        } catch (CertificateEncodingException e) {
            throw new IllegalStateException("Invalid client certificate", e);
        }
        target.authCertPrivKey = mServerPrivKey;
        target.authCertPrivKeyType = mServerPrivKeyType;
        target.authCertKeyStoreAlias = mServerKeyStoreAlias;
    }

    private void refreshCertificateSummary() {
        if (mServerCert == null) {
            mServerAuthSASLExtFP.setText(R.string.server_sasl_ext_none);
            return;
        }
        if (!isClientCertificateUsable()) {
            mServerAuthSASLExtFP.setText(R.string.server_client_certificate_missing_key);
            return;
        }
        try {
            String sha512 = ClientCertificateManager.fingerprint(mServerCert, "SHA-512");
            String sha1 = ClientCertificateManager.fingerprint(mServerCert, "SHA-1");
            String location = getString(mServerKeyStoreAlias == null
                    ? R.string.server_client_certificate_portable
                    : R.string.server_client_certificate_protected);
            mServerAuthSASLExtFP.setText(
                    getString(R.string.server_client_certificate_fingerprints, sha512, sha1) +
                            "\n" + location);
        } catch (java.security.GeneralSecurityException e) {
            Log.e(TAG, "Could not calculate certificate fingerprints", e);
            mServerAuthSASLExtFP.setText(R.string.server_sasl_ext_none);
        }
    }

    private void showCertificateRegistrationGuide() {
        String message = getString(R.string.server_client_certificate_help_text);
        if (isClientCertificateUsable()) {
            try {
                final String sha512 = ClientCertificateManager.fingerprint(
                        mServerCert, "SHA-512");
                final String sha1 = ClientCertificateManager.fingerprint(mServerCert, "SHA-1");
                new AlertDialog.Builder(this)
                        .setTitle(R.string.server_client_certificate_help_title)
                        .setMessage(message + getString(
                                R.string.server_client_certificate_help_fingerprint, sha512, sha1))
                        .setPositiveButton(R.string.server_client_certificate_copy_sha512,
                                (dialog, which) -> copyFingerprint(sha512))
                        .setNeutralButton(R.string.server_client_certificate_copy_sha1,
                                (dialog, which) -> copyFingerprint(sha1))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return;
            } catch (java.security.GeneralSecurityException e) {
                Log.e(TAG, "Could not calculate certificate fingerprints", e);
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.server_client_certificate_help_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void copyFingerprint(String fingerprint) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(
                Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("IRC certificate fingerprint",
                    fingerprint));
            Toast.makeText(this, R.string.server_client_certificate_copy_done,
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void discardProtectedKey(String alias) {
        AppExecutors.IO.execute(() -> {
            try {
                ClientCertificateManager.deleteProtectedIdentity(alias);
            } catch (java.security.GeneralSecurityException e) {
                Log.w(TAG, "Could not clean up uncommitted client key", e);
            }
        });
    }

    private void discardPendingProtectedKey() {
        String alias = mPendingKeyStoreAlias;
        mPendingKeyStoreAlias = null;
        if (alias != null)
            discardProtectedKey(alias);
    }

    private void generateCert() {
        mServerAuthSASLExtCreateButton.setEnabled(false);
        mServerAuthSASLExtImportButton.setEnabled(false);
        AppExecutors.IO.execute(() -> {
            try {
                ClientCertificateManager.Identity identity =
                        ClientCertificateManager.generateProtectedIdentity();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        discardProtectedKey(identity.alias);
                        return;
                    }
                    discardPendingProtectedKey();
                    mPendingKeyStoreAlias = identity.alias;
                    mServerCert = identity.certificate;
                    mServerKeyStoreAlias = identity.alias;
                    mServerPrivKey = null;
                    mServerPrivKeyType = null;
                    mServerClientCertificateEnabled.setChecked(true);
                    mServerAuthSASLExtCreateButton.setEnabled(true);
                    mServerAuthSASLExtImportButton.setEnabled(true);
                    refreshCertificateSummary();
                    showCertificateRegistrationGuide();
                });
            } catch (Exception e) {
                Log.e(TAG, "Could not generate Android Keystore client certificate", e);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed())
                        return;
                    mServerAuthSASLExtCreateButton.setEnabled(true);
                    mServerAuthSASLExtImportButton.setEnabled(true);
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.error_generic)
                            .setMessage(R.string.server_client_certificate_generate_failed)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                });
            }
        });
    }

    private static String nullifyIfEmpty(String val) {
        if (TextUtils.isEmpty(val))
            return null;
        return val;
    }

    private static class ResettablePasswordHelper {

        private StaticLabelTextInputLayout mContainer;
        private EditText mEditText;
        private View mResetButton;
        private String mProtectedValue;

        private final TextWatcher mResetWatcher = new SimpleTextWatcher((s) -> {
            if (s.length() > 0) {
                mResetButton.setVisibility(View.GONE);
                setPasswordVisibilityEnabled(true);
            } else {
                mResetButton.setVisibility(View.VISIBLE);
                setPasswordVisibilityEnabled(false);
            }
        });

        public ResettablePasswordHelper(StaticLabelTextInputLayout ctr, EditText editText,
                                        View resetBtn) {
            mContainer = ctr;
            mEditText = editText;
            mResetButton = resetBtn;

            mResetButton.setOnClickListener((v) -> {
                mContainer.setForceShowHint(false);
                mResetButton.setVisibility(View.GONE);
                setPasswordVisibilityEnabled(true);
                mEditText.removeTextChangedListener(mResetWatcher);
            });
        }

        public void setHasProtectedPassword(String password) {
            mResetButton.setVisibility(View.VISIBLE);
            mContainer.setForceShowHint(true);
            mEditText.setHint(R.string.server_password_unchanged);
            mEditText.addTextChangedListener(mResetWatcher);
            setPasswordVisibilityEnabled(false);
            mProtectedValue = password;
        }

        private void setPasswordVisibilityEnabled(boolean enabled) {
            mContainer.setEndIconMode(enabled ? TextInputLayout.END_ICON_PASSWORD_TOGGLE :
                    TextInputLayout.END_ICON_NONE);
        }

        public String getPassword() {
            if (mResetButton.getVisibility() == View.VISIBLE)
                return mProtectedValue;
            return mEditText.getText().toString();
        }
    }
}
