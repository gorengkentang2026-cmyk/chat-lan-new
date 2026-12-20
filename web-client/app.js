(() => {
  const safeGet = (k, def = '') => { try { return localStorage.getItem(k) ?? def; } catch { return def; } };
  const safeSet = (k, v) => { try { localStorage.setItem(k, v); } catch {} };

  const deviceId = safeGet('chatlan_devid') || ('dev_' + Math.random().toString(36).slice(2, 12));
  safeSet('chatlan_devid', deviceId);

  const userId = safeGet('chatlan_uid') || ('web_' + Math.random().toString(36).slice(2, 10));
  safeSet('chatlan_uid', userId);

  let firstName = safeGet('chatlan_fname');
  let lastName = safeGet('chatlan_lname');
  let accountRegistered = safeGet('chatlan_registered') === '1';
  let myName = (firstName + ' ' + lastName).trim();
  let myAvatarUrl = safeGet('chatlan_avatar');

  let pendingImageUrl = '';
  let pendingVideoUrl = '';
  let pendingFileUrl = '';
  let pendingFileName = '';
  let replyTarget = null;
  let ws = null;
  let typingTimer = null;
  let isTyping = false;
  let searchQuery = '';

  let activeRoomId = '';
  let activeTargetUserId = '';
  let currentTab = 'chats'; // 'chats', 'active', 'contacts'
  let pendingPinGroup = null;
  let groupsListData = (() => {
    try { return (JSON.parse(safeGet('chatlan_groups') || '[]')).filter((g) => g.id !== 'general'); }
    catch { return []; }
  })();
  let usersListData = [];
  let knownUsersData = (() => {
    try { return JSON.parse(safeGet('chatlan_known_users') || '[]'); }
    catch { return []; }
  })();
  const hiddenContactIds = (() => {
    try { return new Set(JSON.parse(safeGet('chatlan_hidden_contacts') || '[]')); }
    catch { return new Set(); }
  })();
  const messagesByRoom = (() => {
    try { return JSON.parse(safeGet('chatlan_history') || '{}'); }
    catch { return {}; }
  })();
  const unreadByRoom = {};

  const STICKERS = ['😎', '🥳', '🔥', '🚀', '❤️', '😂', '😭', '🤯', '👍', '👏', '🙌', '💯', '🤩', '😴', '🤖', '🎉'];
  const REACTION_EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🔥'];

  function saveLocalHistory() {
    safeSet('chatlan_history', JSON.stringify(messagesByRoom));
    safeSet('chatlan_groups', JSON.stringify(groupsListData));
    safeSet('chatlan_known_users', JSON.stringify(knownUsersData));
  }

  // Elements
  const toastBanner = document.getElementById('toastBanner');
  const setupModal = document.getElementById('setupModal');
  const appShell = document.getElementById('appShell');
  const setupAvatarInput = document.getElementById('setupAvatarInput');
  const setupAvatarPreview = document.getElementById('setupAvatarPreview');
  const setupAvatarPlaceholder = document.getElementById('setupAvatarPlaceholder');
  const firstNameInput = document.getElementById('firstNameInput');
  const lastNameInput = document.getElementById('lastNameInput');
  const accountLockNotice = document.getElementById('accountLockNotice');
  const joinBtn = document.getElementById('joinBtn');

  const connectionStatus = document.getElementById('connectionStatus');
  const myAvatarWrap = document.getElementById('myAvatarWrap');
  const searchChatInput = document.getElementById('searchChatInput');
  const tabChatsBtn = document.getElementById('tabChatsBtn');
  const tabActiveBtn = document.getElementById('tabActiveBtn');
  const tabContactsBtn = document.getElementById('tabContactsBtn');
  const conversationsListEl = document.getElementById('conversationsList');
  const onlineCountBadge = document.getElementById('onlineCountBadge');
  const inviteMemberBtn = document.getElementById('inviteMemberBtn');

  const openCreateGroupBtn = document.getElementById('openCreateGroupBtn');
  const createGroupModal = document.getElementById('createGroupModal');
  const newGroupNameInput = document.getElementById('newGroupNameInput');
  const newGroupPinInput = document.getElementById('newGroupPinInput');
  const groupAccessRadios = document.querySelectorAll('input[name="groupAccess"]');
  const groupAvatarInput = document.getElementById('groupAvatarInput');
  const groupAvatarPreview = document.getElementById('groupAvatarPreview');
  const groupAvatarPlaceholder = document.getElementById('groupAvatarPlaceholder');
  const cancelCreateGroupBtn = document.getElementById('cancelCreateGroupBtn');
  const confirmCreateGroupBtn = document.getElementById('confirmCreateGroupBtn');

  const activeRoomTitle = document.getElementById('activeRoomTitle');
  const headerAvatarWrap = document.getElementById('headerAvatarWrap');
  const headerTitleWrap = document.getElementById('headerTitleWrap');
  const backToHomeBtn = document.getElementById('backToHomeBtn');
  const clearChatBtn = document.getElementById('clearChatBtn');
  const messagesContainer = document.getElementById('messagesContainer');
  const typingIndicator = document.getElementById('typingIndicator');
  const chatForm = document.getElementById('chatForm');
  const messageInput = document.getElementById('messageInput');
  const attachPlusBtn = document.getElementById('attachPlusBtn');
  const attachMenuPopup = document.getElementById('attachMenuPopup');
  const menuTakePhotoBtn = document.getElementById('menuTakePhotoBtn');
  const menuPickMediaBtn = document.getElementById('menuPickMediaBtn');
  const menuPickDocBtn = document.getElementById('menuPickDocBtn');
  const cameraCaptureInput = document.getElementById('cameraCaptureInput');
  const chatImageInput = document.getElementById('chatImageInput');
  const chatDocInput = document.getElementById('chatDocInput');
  const mentionPopup = document.getElementById('mentionPopup');
  const webCallBtn = document.getElementById('webCallBtn');
  const deleteWebAvatarBtn = document.getElementById('deleteWebAvatarBtn');

  const replyBar = document.getElementById('replyBar');
  const replyTargetName = document.getElementById('replyTargetName');
  const replyTargetText = document.getElementById('replyTargetText');
  const cancelReplyBtn = document.getElementById('cancelReplyBtn');

  const imagePreviewBar = document.getElementById('imagePreviewBar');
  const pendingImageThumb = document.getElementById('pendingImageThumb');
  const pendingVideoThumb = document.getElementById('pendingVideoThumb');
  const pendingMediaCaption = document.getElementById('pendingMediaCaption');
  const removePendingImgBtn = document.getElementById('removePendingImgBtn');

  const lightboxModal = document.getElementById('lightboxModal');
  const lightboxImg = document.getElementById('lightboxImg');
  const closeLightboxBtn = document.getElementById('closeLightboxBtn');
  const downloadLightboxImgBtn = document.getElementById('downloadLightboxImgBtn');

  const openWebSettingsBtn = document.getElementById('openWebSettingsBtn');
  const webSettingsModal = document.getElementById('webSettingsModal');
  const closeWebSettingsBtn = document.getElementById('closeWebSettingsBtn');
  const editAvatarInput = document.getElementById('editAvatarInput');
  const editAvatarPreview = document.getElementById('editAvatarPreview');
  const editAvatarPlaceholder = document.getElementById('editAvatarPlaceholder');
  const settingsAccountName = document.getElementById('settingsAccountName');
  const editWebNameBtn = document.getElementById('editWebNameBtn');
  const settingsBrowserUrl = document.getElementById('settingsBrowserUrl');
  const settingsCopyUrlBtn = document.getElementById('settingsCopyUrlBtn');
  const settingsAccountCode = document.getElementById('settingsAccountCode');
  const settingsCopyCodeBtn = document.getElementById('settingsCopyCodeBtn');
  const toggleWebAppearanceBtn = document.getElementById('toggleWebAppearanceBtn');
  const webAppearanceBody = document.getElementById('webAppearanceBody');
  const webAppearanceChevron = document.getElementById('webAppearanceChevron');
  const toggleWebGuideBtn = document.getElementById('toggleWebGuideBtn');
  const webGuideBody = document.getElementById('webGuideBody');
  const webGuideChevron = document.getElementById('webGuideChevron');
  const setWebPinBtn = document.getElementById('setWebPinBtn');
  const toggleThemeBtn = document.getElementById('toggleThemeBtn');
  const toggleLangBtn = document.getElementById('toggleLangBtn');
  const toggleFontSizeBtn = document.getElementById('toggleFontSizeBtn');
  const toggleBubbleColorBtn = document.getElementById('toggleBubbleColorBtn');
  const toggleNotifSoundBtn = document.getElementById('toggleNotifSoundBtn');
  const toggleNotifVibrateBtn = document.getElementById('toggleNotifVibrateBtn');
  const toggleWebRingtoneBtn = document.getElementById('toggleWebRingtoneBtn');
  const groupSettingsModal = document.getElementById('groupSettingsModal');
  const closeGroupSettingsBtn = document.getElementById('closeGroupSettingsBtn');
  const editGroupAvatarInput = document.getElementById('editGroupAvatarInput');
  const editGroupAvatarPreview = document.getElementById('editGroupAvatarPreview');
  const editGroupAvatarPlaceholder = document.getElementById('editGroupAvatarPlaceholder');
  const btnViewGroupMembersWeb = document.getElementById('btnViewGroupMembersWeb');
  const btnRenameGroupWeb = document.getElementById('btnRenameGroupWeb');
  const btnDeleteGroupPhotoWeb = document.getElementById('btnDeleteGroupPhotoWeb');
  const btnInviteMemberWeb = document.getElementById('btnInviteMemberWeb');
  const btnRemoveMemberWeb = document.getElementById('btnRemoveMemberWeb');
  const btnEditGroupPinWeb = document.getElementById('btnEditGroupPinWeb');
  const btnPromoteAdminWeb = document.getElementById('btnPromoteAdminWeb');
  const btnDeleteGroupWeb = document.getElementById('btnDeleteGroupWeb');
  const toggleWebNetworkBtn = document.getElementById('toggleWebNetworkBtn');
  const webNetworkBody = document.getElementById('webNetworkBody');
  const webNetworkChevron = document.getElementById('webNetworkChevron');
  const webNetworkHost = document.getElementById('webNetworkHost');
  const reconnectWsBtn = document.getElementById('reconnectWsBtn');

  let pendingGroupAvatarUrl = '';
  let currentTheme = safeGet('chatlan_theme', 'dark');
  let currentLang = safeGet('chatlan_lang', 'id');
  let currentFontSize = safeGet('chatlan_font_size', 'normal');
  let currentBubbleColor = safeGet('chatlan_bubble_color', 'default');
  let currentNotifSound = safeGet('chatlan_notif_sound', '1') === '1';
  let currentNotifVibrate = safeGet('chatlan_notif_vibrate', '1') === '1';

  function applyThemeAndLang() {
    if (currentTheme === 'light') {
      document.documentElement.setAttribute('data-theme', 'light');
    } else {
      document.documentElement.removeAttribute('data-theme');
    }
    const fontPx = currentFontSize === 'small' ? '10px' : (currentFontSize === 'large' ? '16.5px' : '13px');
    document.documentElement.style.setProperty('--msg-font-size', fontPx);

    const bubbleMap = {
      default: { bg: 'linear-gradient(135deg, #5b52f5 0%, #3b82f6 100%)', text: '#ffffff', label: '🎨 Biru' },
      pastel_green: { bg: 'linear-gradient(135deg, #a7f3d0 0%, #6ee7b7 100%)', text: '#064e3b', label: '🌿 Hijau Pastel' },
      pastel_purple: { bg: 'linear-gradient(135deg, #ddd6fe 0%, #c4b5fd 100%)', text: '#3b0764', label: '💜 Ungu Pastel' },
      pastel_peach: { bg: 'linear-gradient(135deg, #fed7aa 0%, #fdba74 100%)', text: '#7c2d12', label: '🍑 Peach Pastel' }
    };
    const bCfg = bubbleMap[currentBubbleColor] || bubbleMap.default;
    document.documentElement.style.setProperty('--sent-bubble', bCfg.bg);
    document.documentElement.style.setProperty('--sent-text', bCfg.text);
    toggleBubbleColorBtn.textContent = bCfg.label;

    const en = currentLang === 'en';
    toggleThemeBtn.textContent = currentTheme === 'light' ? '☀️ Light' : '🌙 Dark';
    toggleLangBtn.textContent = en ? '🌐 English' : '🌐 Indonesia';
    toggleFontSizeBtn.textContent = currentFontSize === 'small'
      ? (en ? 'Aa Small' : 'Aa Kecil')
      : (currentFontSize === 'large' ? (en ? 'Aa Large' : 'Aa Besar') : (en ? 'Aa Normal' : 'Aa Sedang'));
    document.getElementById('fontSizeSettingLabel').textContent = en ? 'Font Size' : 'Ukuran Font';
    document.getElementById('webSettingsTitle').textContent = en ? 'Settings & Account' : 'Pengaturan & Akun';
    document.getElementById('settingsAccountSub').textContent = en ? 'Tap photo to change avatar' : 'Ketuk foto untuk ubah avatar';
    document.getElementById('settingsBrowserLabel').textContent = en ? 'Web Browser Address' : 'Alamat Web Browser';
    document.getElementById('settingsCodeLabel').textContent = en ? 'My Account Code (for Adding Contact)' : 'Kode Akun Saya (untuk Tambah Kontak)';
    settingsCopyUrlBtn.textContent = en ? 'Copy' : 'Salin';
    settingsCopyCodeBtn.textContent = en ? 'Copy Code' : 'Salin Kode';
    editWebNameBtn.textContent = en ? '✏ Edit Name' : '✏ Ubah Nama';
    document.getElementById('webAppearanceTitle').textContent = en ? 'Appearance, Language & Font' : 'Tampilan, Bahasa & Font';
    document.getElementById('webGuideTitle').textContent = en ? '📖 Usage Guide' : '📖 Panduan Penggunaan';
    document.getElementById('webSecurityTitle').textContent = en ? '🔒 App PIN Lock' : '🔒 Kunci PIN Aplikasi';
    document.getElementById('themeSettingLabel').textContent = en ? 'Appearance' : 'Tema Tampilan';
    document.getElementById('langSettingLabel').textContent = en ? 'Language' : 'Bahasa';
    const notifSoundLbl = document.getElementById('notifSoundSettingLabel');
    const notifVibLbl = document.getElementById('notifVibrateSettingLabel');
    if (notifSoundLbl) notifSoundLbl.textContent = en ? '🔔 Notification Sound' : '🔔 Nada Dering Notifikasi';
    if (notifVibLbl) notifVibLbl.textContent = en ? '📳 Notification Vibration' : '📳 Getar Notifikasi';
    if (toggleNotifSoundBtn) toggleNotifSoundBtn.textContent = currentNotifSound ? (en ? '🔊 Yes' : '🔊 Ya') : (en ? '🔇 No' : '🔇 Tidak');
    if (toggleNotifVibrateBtn) toggleNotifVibrateBtn.textContent = currentNotifVibrate ? (en ? '📳 Yes' : '📳 Ya') : (en ? '📴 No' : '📴 Tidak');
    const apkTitle = document.getElementById('webApkDownloadTitle');
    const apkSub = document.getElementById('webApkDownloadSub');
    const apkLink = document.getElementById('downloadApkLink');
    if (apkTitle) apkTitle.textContent = en ? '📱 Pure Android App (.apk)' : '📱 Aplikasi Android Murni (.apk)';
    if (apkSub) apkSub.textContent = en ? 'Download directly over WiFi without internet' : 'Unduh langsung lewat WiFi tanpa internet';
    if (apkLink) apkLink.textContent = en ? '⬇️ Download APK' : '⬇️ Unduh APK';
    document.getElementById('webNetworkTitle').textContent = en ? 'WiFi & LAN IP Network' : 'Jaringan WiFi & IP LAN';
    openCreateGroupBtn.textContent = currentTab === 'contacts'
      ? (en ? '+ Add Contact' : '+ Kontak')
      : (en ? '+ New Group' : '+ Grup Baru');
    searchChatInput.placeholder = en ? '🔍 Search chats, groups, or users...' : '🔍 Cari obrolan, grup, atau pengguna...';
    messageInput.placeholder = en ? 'Type a message...' : 'Ketik pesan...';
    webGuideBody.textContent = en
      ? '1. ANDROID & CONNECTING DEVICES: Connect all phones/laptops to the same WiFi/Hotspot (no internet needed). Open the Web Browser Address from Host Settings on other devices (never use 127.0.0.1 on other devices), or tap Download APK.\n2. NETWORK BUTTONS: Refresh IP updates your IP display after switching WiFi; Auto IP finds the Host automatically; Set as WiFi Host turns a phone into the server; Join This IP connects manually to the Host IP.\n3. PC HOST: Run pc-host/start-pc-host.bat (python pc-host/server.py).\n4. CAMERA, @MENTION & DRAFT: Tap + for Camera/Gallery; type @ to pick a contact; unsent text auto-saves as Draft.\n5. VOICE CALL & GROUPS: Tap 📞 to call. Tap group header to view members, edit/remove photo, invite/kick members, or change PIN. Deleted messages turn into "This message was deleted" for everyone.'
      : '1. CARA PAKAI ANDROID & SAMBUNG KE PERANGKAT LAIN: Hubungkan semua HP/Laptop ke WiFi/Hotspot yang sama (tanpa internet). Buka Alamat Web Browser dari Pengaturan HP Host di perangkat lain (jangan pakai 127.0.0.1 di perangkat lain), atau klik Unduh APK.\n2. KEGUNAAN TOMBOL IP: Refresh IP memperbarui tampilan IP WiFi terbaru; Auto IP otomatis mencari Host; Jadikan Host WiFi menjadikan HP sebagai server utama; Gabung IP Ini menyambung manual ke IP Host.\n3. PC HOST: Jalankan pc-host/start-pc-host.bat (python pc-host/server.py).\n4. KAMERA, @MENTION & DRAFT: Ketuk + untuk foto kamera/galeri; ketik @ untuk pilih kontak; pesan belum terkirim otomatis jadi Draft.\n5. TELFON & GRUP: Ketuk 📞 untuk telfon. Ketuk header grup untuk lihat anggota, edit/hapus foto, undang/keluarkan anggota, atau ubah PIN. Pesan terhapus berubah menjadi "Pesan ini telah dihapus" di semua perangkat.';
    if (deleteWebAvatarBtn) deleteWebAvatarBtn.textContent = en ? '🗑 Remove Photo' : '🗑 Hapus Foto Profil';
  }
  applyThemeAndLang();

  // Initialize saved profile
  if (accountRegistered) {
    firstNameInput.value = firstName;
    lastNameInput.value = lastName;
    firstNameInput.disabled = true;
    lastNameInput.disabled = true;
    accountLockNotice.classList.remove('hidden');
  }
  if (myAvatarUrl) {
    setupAvatarPreview.src = myAvatarUrl;
    setupAvatarPreview.classList.remove('hidden');
    setupAvatarPlaceholder.classList.add('hidden');
  }
  settingsBrowserUrl.textContent = window.location.origin;
  settingsAccountCode.textContent = userId;
  settingsCopyCodeBtn.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(userId);
      settingsCopyCodeBtn.textContent = currentLang === 'en' ? 'Copied!' : 'Disalin!';
      setTimeout(() => (settingsCopyCodeBtn.textContent = currentLang === 'en' ? 'Copy Code' : 'Salin Kode'), 1500);
    } catch {}
  });
  webNetworkHost.textContent = window.location.host;

  // Build Sticker Panel
  attachPlusBtn.addEventListener('click', () => {
    attachMenuPopup.classList.toggle('hidden');
  });
  if (menuTakePhotoBtn && cameraCaptureInput) {
    menuTakePhotoBtn.addEventListener('click', () => {
      attachMenuPopup.classList.add('hidden');
      cameraCaptureInput.click();
    });
    cameraCaptureInput.addEventListener('change', (e) => {
      const file = e.target.files[0];
      if (!file) return;
      const dt = new DataTransfer();
      dt.items.add(file);
      chatImageInput.files = dt.files;
      chatImageInput.dispatchEvent(new Event('change'));
      cameraCaptureInput.value = '';
    });
  }
  menuPickMediaBtn.addEventListener('click', () => {
    attachMenuPopup.classList.add('hidden');
    chatImageInput.click();
  });
  if (menuPickDocBtn && chatDocInput) {
    menuPickDocBtn.addEventListener('click', () => {
      attachMenuPopup.classList.add('hidden');
      chatDocInput.click();
    });
    chatDocInput.addEventListener('change', async (e) => {
      const file = e.target.files[0];
      if (!file) return;
      try {
        pendingImageUrl = '';
        pendingVideoUrl = '';
        pendingFileUrl = '';
        pendingFileName = '';
        pendingImageThumb.classList.add('hidden');
        pendingVideoThumb.classList.add('hidden');
        imagePreviewBar.classList.remove('hidden');
        pendingMediaCaption.textContent = `Mengunggah ${file.name}...`;
        pendingFileUrl = await uploadVideoFile(file);
        pendingFileName = file.name;
        pendingMediaCaption.textContent = `📄 ${file.name} siap dikirim`;
      } catch {
        alert('Gagal mengunggah dokumen.');
        imagePreviewBar.classList.add('hidden');
        pendingFileUrl = '';
        pendingFileName = '';
      }
      chatDocInput.value = '';
    });
  }

  if (webCallBtn) {
    webCallBtn.addEventListener('click', () => {
      if (!activeRoomId || !ws || ws.readyState !== WebSocket.OPEN) return;
      playNotificationChime();
      ws.send(JSON.stringify({
        type: 'call_signal',
        action: 'invite',
        roomId: activeRoomId,
        targetUserId: activeTargetUserId || ''
      }));
      const cancelCall = !confirm(`📞 Memanggil ${activeRoomTitle.textContent}...\nKlik OK untuk tetap menunggu, atau Cancel untuk batalkan.`);
      if (cancelCall) {
        ws.send(JSON.stringify({
          type: 'call_signal',
          action: 'end',
          roomId: activeRoomId,
          targetUserId: activeTargetUserId || ''
        }));
        sendChatPayload({ text: '📞 Panggilan tak terjawab' });
      }
    });
  }

  if (deleteWebAvatarBtn) {
    deleteWebAvatarBtn.addEventListener('click', () => {
      const msg = currentLang === 'en' ? 'Remove your profile photo?' : 'Yakin ingin menghapus foto profil?';
      if (!confirm(msg)) return;
      myAvatarUrl = '';
      safeSet('chatlan_avatar', '');
      renderAvatarElement(myAvatarWrap, myName, '');
      renderAvatarElement(settingsAvatarWrap, myName, '');
      if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'update_profile', userId, name: myName, avatarUrl: '' }));
      }
      showToast(currentLang === 'en' ? 'Profile photo removed' : 'Foto profil dihapus');
    });
  }

  function showToast(text) {
    toastBanner.textContent = text;
    toastBanner.classList.remove('hidden');
    clearTimeout(toastBanner._t);
    toastBanner._t = setTimeout(() => toastBanner.classList.add('hidden'), 3500);
  }

  function playNotificationChime() {
    try {
      const AudioCtx = window.AudioContext || window.webkitAudioContext;
      if (!AudioCtx) return;
      const ctx = new AudioCtx();
      const now = ctx.currentTime;
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(660, now);
      osc.frequency.setValueAtTime(880, now + 0.08);
      gain.gain.setValueAtTime(0.08, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.22);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.22);
    } catch {}
  }

  function notifyNewMessage(msg) {
    if (msg.userId === userId) return;
    const preview = msg.sticker
      ? `Mengirim stiker ${msg.sticker}`
      : (msg.videoUrl ? 'Mengirim video' : (msg.imageUrl ? 'Mengirim foto' : msg.text));
    try {
      if (currentNotifSound) playNotificationChime();
      if (currentNotifVibrate && navigator.vibrate) navigator.vibrate([120, 60, 120]);
      if (document.hidden && 'Notification' in window && Notification.permission === 'granted') {
        new Notification(`RDA Messenger — ${msg.name}`, { body: preview, icon: '/favicon.png' });
      } else if (msg.roomId !== activeRoomId) {
        showToast(`💬 ${msg.name}: ${preview}`);
      }
    } catch {}
  }

  async function compressAndUploadImage(file, maxSize = 1080) {
    const dataUrl = await new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result);
      reader.onerror = reject;
      reader.readAsDataURL(file);
    });
    const img = await new Promise((resolve, reject) => {
      const i = new Image();
      i.onload = () => resolve(i);
      i.onerror = reject;
      i.src = dataUrl;
    });
    let { width, height } = img;
    if (width > maxSize || height > maxSize) {
      if (width > height) { height = Math.round((height * maxSize) / width); width = maxSize; }
      else { width = Math.round((width * maxSize) / height); height = maxSize; }
    }
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    canvas.getContext('2d').drawImage(img, 0, 0, width, height);
    const compressedBase64 = canvas.toDataURL('image/jpeg', 0.82).split(',')[1];
    const res = await fetch('/api/upload', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ext: 'jpg', data: compressedBase64 })
    });
    if (!res.ok) throw new Error('Upload gagal');
    return (await res.json()).url;
  }

  async function uploadVideoFile(file) {
    const ext = (file.name.split('.').pop() || 'mp4').toLowerCase();
    const res = await fetch(`/api/upload-raw?ext=${encodeURIComponent(ext)}`, {
      method: 'POST',
      body: file
    });
    if (!res.ok) throw new Error('Upload video gagal');
    return (await res.json()).url;
  }

  function renderAvatarElement(container, name, avatarUrl, fallbackIcon = '') {
    container.innerHTML = '';
    if (avatarUrl) {
      const img = document.createElement('img');
      img.src = avatarUrl;
      img.alt = name || 'User';
      img.onerror = () => {
        if (fallbackIcon !== '#') {
          img.onerror = null;
          img.src = 'default-avatar.jpg';
        } else {
          container.textContent = '#';
        }
      };
      container.appendChild(img);
    } else if (fallbackIcon !== '#') {
      const img = document.createElement('img');
      img.src = 'default-avatar.jpg';
      img.alt = name || 'User';
      container.appendChild(img);
    } else {
      container.textContent = '#';
    }
  }

  function formatTime(ts) {
    if (!ts) return '';
    return new Date(ts).toLocaleTimeString('id-ID', { hour: '2-digit', minute: '2-digit' });
  }

  function formatLastMessage(msg, fallback) {
    if (!msg) return fallback;
    if (msg.type === 'system') return msg.text;
    const prefix = msg.userId === userId ? 'Anda: ' : (msg.name ? `${msg.name}: ` : '');
    if (msg.sticker) return `${prefix}Stiker ${msg.sticker}`;
    if (msg.videoUrl) return `${prefix}🎥 Video`;
    if (msg.fileUrl) return `${prefix}📄 ${msg.fileName || 'Dokumen'}`;
    if (msg.imageUrl) return `${prefix}📷 Foto`;
    return `${prefix}${msg.text}`;
  }

  function appendSystemMessage(text) {
    const div = document.createElement('div');
    div.className = 'system-msg';
    div.textContent = text;
    messagesContainer.appendChild(div);
    messagesContainer.scrollTop = messagesContainer.scrollHeight;
  }

  function renderReactionsInto(container, msg) {
    container.innerHTML = '';
    const reactions = msg.reactions || {};
    Object.keys(reactions).forEach((emoji) => {
      const uids = reactions[emoji] || [];
      if (uids.length === 0) return;
      const pill = document.createElement('button');
      pill.type = 'button';
      pill.className = `reaction-pill ${uids.includes(userId) ? 'mine' : ''}`;
      pill.textContent = `${emoji} ${uids.length}`;
      pill.addEventListener('click', () => sendReaction(msg.id, msg.roomId || activeRoomId, emoji));
      container.appendChild(pill);
    });
  }

  function sendReaction(messageId, roomId, emoji) {
    if (!ws || ws.readyState !== WebSocket.OPEN) return;
    ws.send(JSON.stringify({ type: 'react_message', messageId, roomId, emoji }));
  }

  function setReplyTarget(msg) {
    const snippet = msg.sticker
      ? `Stiker ${msg.sticker}`
      : (msg.videoUrl ? '🎥 Video' : (msg.imageUrl ? '📷 Foto' : msg.text));
    replyTarget = { id: msg.id, name: msg.name || 'User', text: snippet };
    replyTargetName.textContent = replyTarget.name;
    replyTargetText.textContent = replyTarget.text;
    replyBar.classList.remove('hidden');
    messageInput.focus();
  }

  cancelReplyBtn.addEventListener('click', () => {
    replyTarget = null;
    replyBar.classList.add('hidden');
  });

  function appendChatMessage(msg) {
    const isMe = msg.userId === userId;
    const row = document.createElement('div');
    row.className = `msg-row ${isMe ? 'sent' : 'received'}`;
    row.dataset.msgId = msg.id;

    const avatar = document.createElement('div');
    avatar.className = 'avatar-circle small';
    renderAvatarElement(avatar, msg.name, msg.avatarUrl);

    const wrap = document.createElement('div');
    wrap.className = 'msg-wrap';

    const bubble = document.createElement('div');
    bubble.className = 'msg-bubble';

    if (!isMe) {
      const sender = document.createElement('div');
      sender.className = 'msg-sender';
      sender.textContent = msg.name || 'Anonim';
      bubble.appendChild(sender);
    }

    if (msg.replyToId && msg.replyToText) {
      const quote = document.createElement('div');
      quote.className = 'msg-quote';
      const qn = document.createElement('div');
      qn.className = 'msg-quote-name';
      qn.textContent = msg.replyToName || 'User';
      const qt = document.createElement('div');
      qt.className = 'msg-quote-text';
      qt.textContent = msg.replyToText;
      quote.appendChild(qn);
      quote.appendChild(qt);
      bubble.appendChild(quote);
    }

    if (msg.sticker) {
      const stEl = document.createElement('div');
      stEl.className = 'msg-sticker';
      stEl.textContent = msg.sticker;
      bubble.appendChild(stEl);
    }

    if (msg.text) {
      const textEl = document.createElement('div');
      textEl.className = 'msg-text';
      const parts = msg.text.split(/(@[^\s@#]+(?:\s+[^\s@#]+)?)/g);
      parts.forEach((part) => {
        if (part.startsWith('@') && part.length > 1) {
          const span = document.createElement('span');
          span.className = 'mention-highlight';
          span.textContent = part;
          textEl.appendChild(span);
        } else {
          textEl.appendChild(document.createTextNode(part));
        }
      });
      bubble.appendChild(textEl);
    }

    if (msg.imageUrl) {
      const img = document.createElement('img');
      img.className = 'msg-image';
      img.src = msg.imageUrl;
      img.alt = 'Foto';
      img.loading = 'lazy';
      img.addEventListener('click', () => {
        lightboxImg.src = msg.imageUrl;
        if (downloadLightboxImgBtn) {
          downloadLightboxImgBtn.href = msg.imageUrl;
          downloadLightboxImgBtn.download = `RDA_${Date.now()}.jpg`;
        }
        lightboxModal.classList.remove('hidden');
      });
      bubble.appendChild(img);
    }

    if (msg.videoUrl) {
      const vid = document.createElement('video');
      vid.className = 'msg-video';
      vid.src = msg.videoUrl;
      vid.controls = true;
      vid.playsInline = true;
      bubble.appendChild(vid);
      const dlVid = document.createElement('a');
      dlVid.href = msg.videoUrl;
      dlVid.download = `RDA_Video_${msg.timestamp || Date.now()}.mp4`;
      dlVid.textContent = '⬇️ Download Video';
      dlVid.className = 'chip-toggle-btn';
      dlVid.style.cssText = 'display:inline-block;margin-top:6px;text-decoration:none;font-size:11px;padding:4px 10px;';
      bubble.appendChild(dlVid);
    }

    if (msg.fileUrl) {
      const docLink = document.createElement('a');
      docLink.href = msg.fileUrl;
      docLink.download = msg.fileName || 'dokumen';
      docLink.className = 'chip-toggle-btn';
      docLink.style.cssText = 'display:inline-block;margin-top:6px;text-decoration:none;font-size:12px;padding:8px 12px;';
      docLink.textContent = `📄 ${msg.fileName || 'Dokumen'}  ⬇️`;
      bubble.appendChild(docLink);
    }

    const timeEl = document.createElement('div');
    timeEl.className = 'msg-time';
    const timeSpan = document.createElement('span');
    timeSpan.textContent = formatTime(msg.timestamp);
    timeEl.appendChild(timeSpan);
    if (isMe) {
      const tick = document.createElement('span');
      const isRead = msg.status === 'read' || (msg.readBy && msg.readBy.length > 0);
      const isPending = msg.status === 'pending';
      tick.className = `msg-tick ${isRead ? 'read' : ''}`;
      tick.textContent = isPending ? '🕒' : '✓✓';
      timeEl.appendChild(tick);
    }
    bubble.appendChild(timeEl);

    const reactionsRow = document.createElement('div');
    reactionsRow.className = 'reactions-row';
    renderReactionsInto(reactionsRow, msg);

    const actionsRow = document.createElement('div');
    actionsRow.className = 'msg-actions';

    const replyBtn = document.createElement('button');
    replyBtn.type = 'button';
    replyBtn.className = 'msg-action-btn';
    replyBtn.textContent = currentLang === 'en' ? '↩ Reply' : '↩ Balas';
    replyBtn.addEventListener('click', () => setReplyTarget(msg));
    actionsRow.appendChild(replyBtn);

    const copyBtn = document.createElement('button');
    copyBtn.type = 'button';
    copyBtn.className = 'msg-action-btn';
    copyBtn.textContent = currentLang === 'en' ? '📋 Copy' : '📋 Salin';
    copyBtn.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(msg.text || msg.sticker || '');
        showToast(currentLang === 'en' ? 'Message copied' : 'Pesan disalin!');
      } catch {}
    });
    actionsRow.appendChild(copyBtn);

    // Gulir chat ke kanan untuk Reply (Swipe-to-Reply)
    let touchStartX = 0;
    row.addEventListener('touchstart', (ev) => {
      touchStartX = ev.touches[0].clientX;
    }, { passive: true });
    row.addEventListener('touchmove', (ev) => {
      const dx = ev.touches[0].clientX - touchStartX;
      if (dx > 0 && dx < 90) {
        row.style.transform = `translateX(${dx}px)`;
      }
    }, { passive: true });
    row.addEventListener('touchend', (ev) => {
      const dx = ev.changedTouches[0].clientX - touchStartX;
      row.style.transform = '';
      if (dx > 55) setReplyTarget(msg);
    });

    const reactBtn = document.createElement('button');
    reactBtn.type = 'button';
    reactBtn.className = 'msg-action-btn';
    reactBtn.textContent = '😊';

    const picker = document.createElement('div');
    picker.className = 'reaction-picker hidden';
    REACTION_EMOJIS.forEach((em) => {
      const eb = document.createElement('button');
      eb.type = 'button';
      eb.textContent = em;
      eb.addEventListener('click', () => {
        sendReaction(msg.id, msg.roomId || activeRoomId, em);
        picker.classList.add('hidden');
      });
      picker.appendChild(eb);
    });
    reactBtn.addEventListener('click', () => picker.classList.toggle('hidden'));
    actionsRow.appendChild(reactBtn);

    if (isMe) {
      const delBtn = document.createElement('button');
      delBtn.type = 'button';
      delBtn.className = 'msg-action-btn';
      delBtn.textContent = currentLang === 'en' ? '🗑 Delete' : '🗑 Hapus';
      delBtn.addEventListener('click', () => {
        const ok = confirm(currentLang === 'en' ? 'Delete this message?' : 'Yakin ingin menghapus pesan ini?');
        if (ok && ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'delete_message', messageId: msg.id, roomId: msg.roomId || activeRoomId }));
        }
      });
      actionsRow.appendChild(delBtn);
    }

    wrap.appendChild(bubble);
    wrap.appendChild(reactionsRow);
    wrap.appendChild(actionsRow);
    wrap.appendChild(picker);

    row.appendChild(avatar);
    row.appendChild(wrap);
    messagesContainer.appendChild(row);
    messagesContainer.scrollTop = messagesContainer.scrollHeight;
  }

  function getDmRoomId(u1, u2) {
    return 'dm_' + [u1, u2].sort().join('__');
  }

  function renderConversations() {
    const onlineIds = new Set(usersListData.map((u) => u.userId));
    const otherOnline = usersListData.filter((u) => u.userId !== userId && !hiddenContactIds.has(u.userId));
    const allContacts = [...usersListData, ...knownUsersData].filter((u, idx, arr) =>
      u.userId && u.userId !== userId && !hiddenContactIds.has(u.userId) && arr.findIndex((x) => x.userId === u.userId) === idx
    );

    onlineCountBadge.textContent = usersListData.length;
    const en = currentLang === 'en';
    tabChatsBtn.textContent = en ? 'Chats' : 'Obrolan';
    tabActiveBtn.textContent = en ? `Active (${otherOnline.length})` : `Aktif (${otherOnline.length})`;
    tabContactsBtn.textContent = en ? `Contacts (${allContacts.length})` : `Kontak (${allContacts.length})`;

    const items = [];
    if (currentTab === 'chats') {
      groupsListData
        .filter((g) => g.adminId === userId || (g.members || []).includes(userId))
        .forEach((g) => {
        const msgs = messagesByRoom[g.id] || [];
        const last = msgs[msgs.length - 1];
        const lockMark = g.hasPin ? '🔒 ' : '';
        items.push({
          roomId: g.id,
          title: `${lockMark}${g.name}`,
          rawName: g.name,
          subtitle: safeGet('chatlan_draft_' + g.id, '') ? `📝 [Draft] ${safeGet('chatlan_draft_' + g.id, '')}` : formatLastMessage(last, g.hasPin ? 'Grup Pakai PIN' : 'Grup Terbuka'),
          avatarUrl: g.avatarUrl || '',
          isGroup: true,
          groupObj: g,
          isOnline: true,
          targetUserId: '',
          unread: unreadByRoom[g.id] || 0,
          lastTs: last ? last.timestamp : 0
        });
      });

      allContacts.forEach((u) => {
        const dmId = getDmRoomId(userId, u.userId);
        const msgs = messagesByRoom[dmId] || [];
        if (msgs.length > 0 || onlineIds.has(u.userId)) {
          const last = msgs[msgs.length - 1];
          const isOnline = onlineIds.has(u.userId);
          items.push({
            roomId: dmId,
            title: u.name,
            rawName: u.name,
            subtitle: safeGet('chatlan_draft_' + dmId, '') ? `📝 [Draft] ${safeGet('chatlan_draft_' + dmId, '')}` : formatLastMessage(last, isOnline ? `● Online (${u.platform})` : 'Ketuk untuk chat privat'),
            avatarUrl: u.avatarUrl || '',
            isGroup: false,
            isOnline,
            targetUserId: u.userId,
            unread: unreadByRoom[dmId] || 0,
            lastTs: last ? last.timestamp : 0
          });
        }
      });
    } else {
      const source = currentTab === 'active' ? otherOnline : allContacts;
      source.forEach((u) => {
        const dmId = getDmRoomId(userId, u.userId);
        const isOnline = onlineIds.has(u.userId);
        items.push({
          roomId: dmId,
          title: u.name,
          rawName: u.name,
          subtitle: isOnline ? `● Sedang Aktif (${u.platform})` : 'Offline • Akun terdaftar',
          avatarUrl: u.avatarUrl || '',
          isGroup: false,
          isOnline,
          targetUserId: u.userId,
          unread: unreadByRoom[dmId] || 0,
          lastTs: 0
        });
      });
    }

    items.sort((a, b) => {
      if (b.lastTs !== a.lastTs) return b.lastTs - a.lastTs;
      return (b.isOnline ? 1 : 0) - (a.isOnline ? 1 : 0);
    });

    const filtered = items.filter((it) =>
      !searchQuery ||
      it.title.toLowerCase().includes(searchQuery) ||
      it.subtitle.toLowerCase().includes(searchQuery)
    );

    conversationsListEl.innerHTML = '';
    if (filtered.length === 0) {
      const empty = document.createElement('div');
      empty.style.cssText = 'text-align:center;color:var(--text-muted);font-size:13px;padding:28px 14px;';
      empty.textContent = currentTab === 'chats'
        ? (en ? 'No groups or chats yet. Tap + New Group!' : 'Belum ada grup atau chat. Ketuk + Grup Baru!')
        : (en ? 'No users found.' : 'Belum ada pengguna.');
      conversationsListEl.appendChild(empty);
      return;
    }

    filtered.forEach((it) => {
      const row = document.createElement('div');
      row.className = `conv-row ${activeRoomId === it.roomId ? 'active' : ''}`;

      const avWrap = document.createElement('div');
      avWrap.className = 'conv-avatar-wrap';
      const av = document.createElement('div');
      av.className = 'avatar-circle';
      renderAvatarElement(av, it.rawName, it.avatarUrl, it.isGroup ? '#' : '');
      avWrap.appendChild(av);

      if (!it.isGroup && it.isOnline) {
        const dot = document.createElement('span');
        dot.className = 'online-dot';
        avWrap.appendChild(dot);
      }

      const body = document.createElement('div');
      body.className = 'conv-body';

      const top = document.createElement('div');
      top.className = 'conv-top';
      const titleEl = document.createElement('div');
      titleEl.className = 'conv-title';
      titleEl.textContent = it.title;
      const timeEl = document.createElement('div');
      timeEl.className = 'conv-time';
      timeEl.textContent = formatTime(it.lastTs);
      top.appendChild(titleEl);
      top.appendChild(timeEl);

      const bottom = document.createElement('div');
      bottom.className = 'conv-bottom';
      const subEl = document.createElement('div');
      subEl.className = 'conv-sub';
      subEl.textContent = it.subtitle;
      bottom.appendChild(subEl);

      if (it.unread > 0 && activeRoomId !== it.roomId) {
        const badge = document.createElement('span');
        badge.className = 'unread-badge';
        badge.textContent = it.unread;
        bottom.appendChild(badge);
      }

      if (it.isGroup) {
        const delG = document.createElement('button');
        delG.type = 'button';
        delG.className = 'conv-del-btn';
        delG.textContent = '🗑';
        delG.title = en ? 'Delete Group' : 'Hapus Grup';
        delG.addEventListener('click', (ev) => {
          ev.stopPropagation();
          const ok = confirm(
            en
              ? `Delete group "${it.rawName}" and all its messages?`
              : `Yakin ingin menghapus grup "${it.rawName}" beserta riwayat chatnya?`
          );
          if (ok && ws && ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'delete_group', groupId: it.roomId }));
          }
        });
        bottom.appendChild(delG);
      } else if (it.targetUserId) {
        const delC = document.createElement('button');
        delC.type = 'button';
        delC.className = 'conv-del-btn';
        delC.textContent = '🗑';
        delC.title = en ? 'Delete Contact' : 'Hapus Kontak';
        delC.addEventListener('click', (ev) => {
          ev.stopPropagation();
          const ok = confirm(
            en
              ? `Delete contact "${it.rawName}" and its chat history?`
              : `Yakin ingin menghapus kontak "${it.rawName}" beserta riwayat chatnya?`
          );
          if (ok) {
            hiddenContactIds.add(it.targetUserId);
            safeSet('chatlan_hidden_contacts', JSON.stringify([...hiddenContactIds]));
            knownUsersData = knownUsersData.filter((u) => u.userId !== it.targetUserId);
            usersListData = usersListData.filter((u) => u.userId !== it.targetUserId);
            delete messagesByRoom[it.roomId];
            saveLocalHistory();
            if (activeRoomId === it.roomId) switchRoom('', '', '', '');
            else renderConversations();
          }
        });
        bottom.appendChild(delC);
      }

      body.appendChild(top);
      body.appendChild(bottom);
      row.appendChild(avWrap);
      row.appendChild(body);

      row.addEventListener('click', () => {
        if (it.isGroup && it.groupObj && it.groupObj.hasPin &&
            it.groupObj.adminId !== userId &&
            !(it.groupObj.members || []).includes(userId)) {
          const pin = prompt(`🔒 Grup "${it.rawName}" memakai PIN. Masukkan PIN (atau minta undangan Admin):`);
          if (pin && ws && ws.readyState === WebSocket.OPEN) {
            pendingPinGroup = it.groupObj;
            ws.send(JSON.stringify({ type: 'verify_group_pin', groupId: it.roomId, pin: pin.trim() }));
          }
          return;
        }
        const sub = it.isGroup ? '● Terhubung WiFi LAN' : '🔒 Chat Privat 1-on-1';
        switchRoom(it.roomId, it.title, sub, it.targetUserId);
        document.body.classList.add('in-chat');
      });

      conversationsListEl.appendChild(row);
    });
  }

  function switchRoom(roomId, title, subtitle, targetUserId) {
    activeRoomId = roomId;
    activeTargetUserId = targetUserId || '';
    unreadByRoom[roomId] = 0;
    const savedDraft = safeGet('chatlan_draft_' + roomId, '');
    if (messageInput) messageInput.value = savedDraft;
    activeRoomTitle.textContent = title || 'Pilih Obrolan';
    typingIndicator.textContent = subtitle || 'Buat grup atau pilih kontak';

    const grp = groupsListData.find((g) => g.id === roomId);
    if (grp) {
      headerAvatarWrap.classList.remove('hidden');
      renderAvatarElement(headerAvatarWrap, grp.name, grp.avatarUrl, '#');
    } else {
      headerAvatarWrap.classList.add('hidden');
    }
    if (grp && (grp.adminId === userId || (grp.members || []).includes(userId))) {
      inviteMemberBtn.classList.remove('hidden');
    } else {
      inviteMemberBtn.classList.add('hidden');
    }

    messagesContainer.innerHTML = '';
    if (!roomId) {
      const banner = document.createElement('div');
      banner.className = 'welcome-banner';
      banner.innerHTML = `<div class="welcome-icon">💬</div>
        <h4>Selamat datang di RDA Messenger</h4>
        <p>Buat grup baru (Terbuka atau Pakai PIN) atau pilih kontak di samping untuk mulai mengobrol.</p>`;
      messagesContainer.appendChild(banner);
      renderConversations();
      return;
    }

    const list = messagesByRoom[roomId] || [];
    if (list.length === 0) {
      const banner = document.createElement('div');
      banner.className = 'welcome-banner';
      banner.innerHTML = `<div class="welcome-icon">${roomId.startsWith('dm_') ? '🔒' : '⚡'}</div>
        <h4>${title}</h4>
        <p>${roomId.startsWith('dm_') ? 'Pesan di sini hanya terlihat oleh Anda berdua.' : 'Kirim pesan, foto, video, atau stiker langsung lewat WiFi lokal.'}</p>`;
      messagesContainer.appendChild(banner);
    } else {
      list.forEach((m) => {
        if (m.type === 'system') appendSystemMessage(m.text);
        else appendChatMessage(m);
      });
    }
    if (ws && ws.readyState === WebSocket.OPEN && roomId) {
      ws.send(JSON.stringify({ type: 'mark_read', roomId }));
    }
    renderConversations();
  }

  function connectWebSocket() {
    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    if (ws) { try { ws.close(); } catch {} }
    ws = new WebSocket(`${proto}//${window.location.host}/ws`);

    ws.onopen = () => {
      connectionStatus.textContent = '● Terhubung WiFi';
      connectionStatus.className = 'status-pill online';
      ws.send(JSON.stringify({
        type: 'join',
        userId,
        deviceId,
        name: myName,
        avatarUrl: myAvatarUrl,
        platform: 'web'
      }));
    };

    ws.onmessage = (event) => {
      try {
        const data = JSON.parse(event.data);
        if (data.type === 'error') {
          alert(data.message);
        } else if (data.type === 'history') {
          if (data.groups) {
            groupsListData = data.groups.filter((g) => g.id !== 'general');
          }
          usersListData = data.users || [];
          (data.allAccounts || usersListData).forEach((u) => {
            const idx = knownUsersData.findIndex((k) => k.userId === u.userId);
            if (idx >= 0) knownUsersData[idx] = u; else knownUsersData.push(u);
          });
          (data.messages || []).forEach((m) => {
            const rId = m.roomId || 'general';
            if (rId.startsWith('grp_')) {
              const g = groupsListData.find((x) => x.id === rId);
              if (!g || (g.adminId !== userId && !(g.members || []).includes(userId))) return;
            }
            if (!messagesByRoom[rId]) messagesByRoom[rId] = [];
            if (!m.id || !messagesByRoom[rId].some((x) => x.id === m.id)) {
              messagesByRoom[rId].push(m);
            }
          });
          saveLocalHistory();
          switchRoom(
            activeRoomId,
            activeRoomId ? activeRoomTitle.textContent : '',
            activeRoomId.startsWith('dm_') ? '🔒 Chat Privat 1-on-1' : '● Terhubung WiFi LAN',
            activeTargetUserId
          );
        } else if (data.type === 'all_accounts') {
          (data.accounts || []).forEach((u) => {
            const idx = knownUsersData.findIndex((k) => k.userId === u.userId);
            if (idx >= 0) knownUsersData[idx] = u; else knownUsersData.push(u);
          });
          saveLocalHistory();
          renderConversations();
        } else if (data.type === 'pin_verified') {
          if (data.ok && pendingPinGroup && pendingPinGroup.id === data.groupId) {
            const grp = pendingPinGroup;
            pendingPinGroup = null;
            switchRoom(grp.id, `🔒 ${grp.name}`, '● Terhubung WiFi LAN', '');
            document.body.classList.add('in-chat');
          } else {
            alert(currentLang === 'en' ? 'Wrong group PIN!' : 'PIN grup salah!');
          }
        } else if (data.type === 'groups') {
          groupsListData = (data.groups || []).filter((g) => g.id !== 'general');
          saveLocalHistory();
          const curGrp = groupsListData.find((g) => g.id === activeRoomId);
          if (curGrp) {
            activeRoomTitle.textContent = curGrp.hasPin ? `🔒 ${curGrp.name}` : curGrp.name;
            renderAvatarElement(headerAvatarWrap, curGrp.name, curGrp.avatarUrl, '#');
          }
          renderConversations();
        } else if (data.type === 'delete_group') {
          const gId = data.groupId;
          groupsListData = groupsListData.filter((g) => g.id !== gId);
          delete messagesByRoom[gId];
          saveLocalHistory();
          if (activeRoomId === gId) {
            switchRoom('', '', '', '');
          } else {
            renderConversations();
          }
        } else if (data.type === 'users') {
          usersListData = data.users || [];
          usersListData.forEach((u) => {
            const idx = knownUsersData.findIndex((k) => k.userId === u.userId);
            if (idx >= 0) knownUsersData[idx] = u; else knownUsersData.push(u);
          });
          saveLocalHistory();
          renderConversations();
        } else if (data.type === 'chat') {
          const rId = data.roomId || 'general';
          if (rId.startsWith('grp_')) {
            const g = groupsListData.find((x) => x.id === rId);
            if (!g || (g.adminId !== userId && !(g.members || []).includes(userId))) {
              return;
            }
          }
          if (!messagesByRoom[rId]) messagesByRoom[rId] = [];
          const existingIdx = data.id ? messagesByRoom[rId].findIndex((x) => x.id === data.id) : -1;
          if (existingIdx >= 0) {
            const prev = messagesByRoom[rId][existingIdx];
            const rb = (data.readBy && data.readBy.length) ? data.readBy : (prev.readBy || []);
            messagesByRoom[rId][existingIdx] = { ...data, readBy: rb, status: rb.length > 0 ? 'read' : 'sent' };
            saveLocalHistory();
            if (rId === activeRoomId) {
              const tickEl = messagesContainer.querySelector(`[data-msg-id="${data.id}"] .msg-tick`);
              if (tickEl) {
                tickEl.textContent = '✓✓';
                if (rb.length > 0) tickEl.classList.add('read');
              }
            }
          } else {
            messagesByRoom[rId].push({ ...data, status: (data.readBy && data.readBy.length) ? 'read' : 'sent' });
            saveLocalHistory();
            if (rId === activeRoomId) {
              appendChatMessage(data);
              if (data.userId !== userId && ws && ws.readyState === WebSocket.OPEN) {
                ws.send(JSON.stringify({ type: 'mark_read', roomId: rId }));
              }
            } else {
              unreadByRoom[rId] = (unreadByRoom[rId] || 0) + 1;
            }
          }
          renderConversations();
          notifyNewMessage(data);
        } else if (data.type === 'messages_read') {
          const rId = data.roomId;
          const readerId = data.readerId;
          const idSet = new Set(data.messageIds || []);
          const list = messagesByRoom[rId] || [];
          let changed = false;
          list.forEach((m) => {
            if ((idSet.size === 0 || idSet.has(m.id)) && readerId) {
              if (!m.readBy) m.readBy = [];
              if (!m.readBy.includes(readerId)) m.readBy.push(readerId);
              m.status = 'read';
              changed = true;
              if (rId === activeRoomId) {
                const tickEl = messagesContainer.querySelector(`[data-msg-id="${m.id}"] .msg-tick`);
                if (tickEl) {
                  tickEl.textContent = '✓✓';
                  tickEl.classList.add('read');
                }
              }
            }
          });
          if (changed) saveLocalHistory();
        } else if (data.type === 'delete_message') {
          const rId = data.roomId || 'general';
          if (messagesByRoom[rId]) {
            const targetMsg = messagesByRoom[rId].find((m) => m.id === data.messageId);
            if (targetMsg) {
              targetMsg.text = '🚫 Pesan ini telah dihapus';
              targetMsg.imageUrl = '';
              targetMsg.videoUrl = '';
              targetMsg.sticker = '';
              targetMsg.replyToId = '';
              targetMsg.replyToName = '';
              targetMsg.replyToText = '';
              targetMsg.reactions = {};
              saveLocalHistory();
            }
          }
          if (rId === activeRoomId) {
            const el = messagesContainer.querySelector(`[data-msg-id="${data.messageId}"]`);
            if (el) {
              const bubble = el.querySelector('.msg-bubble');
              if (bubble) {
                bubble.innerHTML = '<div class="msg-text" style="font-style:italic;opacity:0.75;">🚫 Pesan ini telah dihapus</div>';
              }
            }
          }
          renderConversations();
        } else if (data.type === 'call_signal') {
          if (data.fromUserId && data.fromUserId !== userId) {
            if (data.action === 'invite') {
              playNotificationChime();
              if (navigator.vibrate) navigator.vibrate([200, 100, 200]);
              const accept = confirm(`📞 Panggilan masuk dari ${data.fromName || 'User'}.\nTerima panggilan?`);
              if (ws && ws.readyState === WebSocket.OPEN) {
                ws.send(JSON.stringify({
                  type: 'call_signal',
                  action: accept ? 'accept' : 'reject',
                  roomId: data.roomId || activeRoomId,
                  targetUserId: data.fromUserId
                }));
              }
              if (accept) {
                showToast(`📞 Terhubung dengan ${data.fromName || 'User'}`);
              }
            } else if (data.action === 'accept') {
              showToast(`📞 ${data.fromName || 'User'} menerima panggilan`);
            } else if (data.action === 'reject') {
              showToast(`📞 ${data.fromName || 'User'} menolak panggilan`);
              sendChatPayload({ text: '📞 Panggilan tak terjawab' });
            } else if (data.action === 'end') {
              showToast('📞 Panggilan berakhir');
            }
          }
        } else if (data.type === 'react_message') {
          const rId = data.roomId || 'general';
          const targetMsg = (messagesByRoom[rId] || []).find((m) => m.id === data.messageId);
          if (targetMsg) {
            targetMsg.reactions = data.reactions || {};
            saveLocalHistory();
          }
          const el = messagesContainer.querySelector(`[data-msg-id="${data.messageId}"] .reactions-row`);
          if (el && targetMsg) renderReactionsInto(el, targetMsg);
        } else if (data.type === 'system') {
          if (!messagesByRoom['general']) messagesByRoom['general'] = [];
          messagesByRoom['general'].push(data);
          if (activeRoomId === 'general') {
            appendSystemMessage(data.text);
          }
        } else if (data.type === 'typing') {
          const rId = data.roomId || 'general';
          if (data.userId !== userId && rId === activeRoomId) {
            typingIndicator.textContent = data.isTyping
              ? `${data.name} sedang mengetik...`
              : (activeRoomId.startsWith('dm_') ? '🔒 Chat Privat 1-on-1' : '● Terhubung WiFi LAN');
          }
        }
      } catch (e) {
        console.error(e);
      }
    };

    ws.onclose = () => {
      connectionStatus.textContent = 'Menghubungkan ulang...';
      connectionStatus.className = 'status-pill offline';
      setTimeout(connectWebSocket, 2500);
    };
  }

  setupAvatarInput.addEventListener('change', async (e) => {
    const file = e.target.files[0];
    if (!file) return;
    try {
      const url = await compressAndUploadImage(file, 400);
      myAvatarUrl = url;
      safeSet('chatlan_avatar', url);
      setupAvatarPreview.src = url;
      setupAvatarPreview.classList.remove('hidden');
      setupAvatarPlaceholder.classList.add('hidden');
    } catch {
      alert('Gagal mengunggah foto profil.');
    }
  });

  function enterRoom() {
    const fn = firstNameInput.value.trim();
    const ln = lastNameInput.value.trim();
    if (!fn) {
      firstNameInput.focus();
      firstNameInput.style.borderColor = '#ff4d6d';
      showToast('Masukkan Nama Depan terlebih dahulu');
      return;
    }
    firstName = fn;
    lastName = ln;
    myName = (fn + ' ' + ln).trim();
    safeSet('chatlan_fname', firstName);
    safeSet('chatlan_lname', lastName);
    safeSet('chatlan_registered', '1');

    try {
      if ('Notification' in window && Notification.permission === 'default') {
        Notification.requestPermission().catch(() => {});
      }
    } catch {}

    settingsAccountName.textContent = myName;
    renderAvatarElement(myAvatarWrap, myName, myAvatarUrl);
    setupModal.classList.add('hidden');
    appShell.classList.remove('hidden');
    renderConversations();
    connectWebSocket();
  }

  joinBtn.addEventListener('click', enterRoom);
  firstNameInput.addEventListener('keydown', (e) => { if (e.key === 'Enter') enterRoom(); });
  lastNameInput.addEventListener('keydown', (e) => { if (e.key === 'Enter') enterRoom(); });

  if (accountRegistered && myName) {
    const savedPin = safeGet('chatlan_app_pin', '');
    if (savedPin) {
      let okPin = false;
      while (!okPin) {
        const entered = prompt('🔒 Masukkan PIN keamanan RDA Messenger:');
        if (entered === savedPin) okPin = true;
        else alert('PIN salah!');
      }
    }
    enterRoom();
  }

  searchChatInput.addEventListener('input', (e) => {
    searchQuery = e.target.value.trim().toLowerCase();
    renderConversations();
  });

  function setActiveTab(tab) {
    currentTab = tab;
    tabChatsBtn.classList.toggle('active', tab === 'chats');
    tabActiveBtn.classList.toggle('active', tab === 'active');
    tabContactsBtn.classList.toggle('active', tab === 'contacts');
    const en = currentLang === 'en';
    openCreateGroupBtn.textContent = tab === 'contacts'
      ? (en ? '+ Add Contact' : '+ Kontak')
      : (en ? '+ New Group' : '+ Grup Baru');
    renderConversations();
  }
  tabChatsBtn.addEventListener('click', () => setActiveTab('chats'));
  tabActiveBtn.addEventListener('click', () => setActiveTab('active'));
  tabContactsBtn.addEventListener('click', () => setActiveTab('contacts'));

  inviteMemberBtn.addEventListener('click', () => {
    const grp = groupsListData.find((g) => g.id === activeRoomId);
    if (!grp || (grp.adminId !== userId && !(grp.members || []).includes(userId))) return;
    const allContacts = [...usersListData, ...knownUsersData].filter((u, idx, arr) =>
      u.userId && u.userId !== userId && !(grp.members || []).includes(u.userId) &&
      arr.findIndex((x) => x.userId === u.userId) === idx
    );
    if (allContacts.length === 0) {
      alert(currentLang === 'en' ? 'All contacts are already in this group.' : 'Semua kontak sudah ada di grup ini.');
      return;
    }
    const listStr = allContacts.map((u, i) => {
      const badge = u.platform === 'android' ? '📱 Android' : '🌐 Browser/PC';
      return `${i + 1}. ${u.name} (${badge})`;
    }).join('\n');
    const choice = prompt(`${currentLang === 'en' ? 'Enter number to invite:' : 'Masukkan nomor kontak untuk diundang:'}\n${listStr}`);
    const idx = parseInt(choice, 10) - 1;
    if (!isNaN(idx) && allContacts[idx] && ws && ws.readyState === WebSocket.OPEN) {
      if (!grp.members) grp.members = [];
      grp.members.push(allContacts[idx].userId);
      ws.send(JSON.stringify({ type: 'invite_to_group', groupId: grp.id, targetUserId: allContacts[idx].userId }));
      showToast(`${allContacts[idx].name} ditambahkan ke grup`);
    }
  });

  backToHomeBtn.addEventListener('click', () => {
    document.body.classList.remove('in-chat');
  });

  chatImageInput.addEventListener('change', async (e) => {
    const file = e.target.files[0];
    if (!file) return;
    await handleMediaFile(file);
    chatImageInput.value = '';
  });

  async function handleMediaFile(file) {
    try {
      pendingImageUrl = '';
      pendingVideoUrl = '';
      pendingFileUrl = '';
      pendingFileName = '';
      pendingImageThumb.classList.add('hidden');
      pendingVideoThumb.classList.add('hidden');
      imagePreviewBar.classList.remove('hidden');

      if (file.type.startsWith('video/')) {
        pendingVideoThumb.src = URL.createObjectURL(file);
        pendingVideoThumb.classList.remove('hidden');
        pendingMediaCaption.textContent = 'Mengunggah video...';
        pendingVideoUrl = await uploadVideoFile(file);
        pendingMediaCaption.textContent = 'Video siap dikirim';
      } else {
        pendingImageThumb.src = URL.createObjectURL(file);
        pendingImageThumb.classList.remove('hidden');
        pendingMediaCaption.textContent = 'Mengunggah foto...';
        pendingImageUrl = await compressAndUploadImage(file, 1080);
        pendingMediaCaption.textContent = 'Foto siap dikirim';
      }
    } catch {
      alert('Gagal mengunggah media.');
      imagePreviewBar.classList.add('hidden');
      pendingImageUrl = '';
      pendingVideoUrl = '';
    }
  }

  messageInput.addEventListener('paste', async (e) => {
    const items = e.clipboardData?.items || [];
    for (const item of items) {
      if (item.type.startsWith('image/')) {
        const file = item.getAsFile();
        if (file) await handleMediaFile(file);
      }
    }
  });

  removePendingImgBtn.addEventListener('click', () => {
    pendingImageUrl = '';
    pendingVideoUrl = '';
    pendingFileUrl = '';
    pendingFileName = '';
    imagePreviewBar.classList.add('hidden');
  });

  function sendChatPayload({ text = '', sticker = '' }) {
    if (!activeRoomId) return;
    const msg = {
      type: 'chat',
      id: 'msg_' + Date.now() + '_' + Math.floor(Math.random() * 900 + 100),
      roomId: activeRoomId,
      targetUserId: activeTargetUserId,
      userId,
      name: myName,
      avatarUrl: myAvatarUrl,
      text,
      imageUrl: pendingImageUrl,
      videoUrl: pendingVideoUrl,
      fileUrl: pendingFileUrl,
      fileName: pendingFileName,
      sticker,
      replyToId: replyTarget ? replyTarget.id : '',
      replyToName: replyTarget ? replyTarget.name : '',
      replyToText: replyTarget ? replyTarget.text : '',
      readBy: [],
      status: 'pending',
      timestamp: Date.now()
    };

    if (!messagesByRoom[activeRoomId]) messagesByRoom[activeRoomId] = [];
    messagesByRoom[activeRoomId].push(msg);
    saveLocalHistory();
    appendChatMessage(msg);
    renderConversations();

    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(msg));
    }
    replyTarget = null;
    replyBar.classList.add('hidden');
  }

  chatForm.addEventListener('submit', (e) => {
    e.preventDefault();
    const text = messageInput.value.trim();
    if (!text && !pendingImageUrl && !pendingVideoUrl && !pendingFileUrl) return;
    sendChatPayload({ text });
    messageInput.value = '';
    safeSet('chatlan_draft_' + activeRoomId, '');
    mentionPopup.classList.add('hidden');
    pendingImageUrl = '';
    pendingVideoUrl = '';
    pendingFileUrl = '';
    pendingFileName = '';
    imagePreviewBar.classList.add('hidden');
    sendTyping(false);
    renderConversations();
  });

  function sendTyping(state) {
    if (!ws || ws.readyState !== WebSocket.OPEN || isTyping === state) return;
    isTyping = state;
    ws.send(JSON.stringify({ type: 'typing', roomId: activeRoomId, userId, name: myName, isTyping: state }));
  }

  messageInput.addEventListener('input', () => {
    sendTyping(true);
    clearTimeout(typingTimer);
    typingTimer = setTimeout(() => sendTyping(false), 1800);

    const val = messageInput.value;
    if (activeRoomId) {
      safeSet('chatlan_draft_' + activeRoomId, val);
    }
    const match = val.match(/(?:^|\s)@([^\s@]*)$/);
    if (match) {
      const q = match[1].toLowerCase();
      const grp = activeRoomId && activeRoomId.startsWith('grp_')
        ? groupsListData.find((g) => g.id === activeRoomId)
        : null;
      const allCand = [...usersListData, ...knownUsersData].filter((u, idx, arr) =>
        u.userId && u.userId !== userId && arr.findIndex((x) => x.userId === u.userId) === idx
      );
      const candidates = allCand.filter((u) =>
        (!grp || grp.adminId === u.userId || (grp.members || []).includes(u.userId)) &&
        u.name.toLowerCase().includes(q)
      );
      if (candidates.length > 0) {
        mentionPopup.innerHTML = '';
        candidates.forEach((u) => {
          const btn = document.createElement('button');
          btn.type = 'button';
          btn.className = 'mention-item';
          btn.textContent = `@${u.name}`;
          btn.addEventListener('click', () => {
            messageInput.value = val.replace(/@([^\s@]*)$/, `@${u.name} `);
            mentionPopup.classList.add('hidden');
            messageInput.focus();
          });
          mentionPopup.appendChild(btn);
        });
        mentionPopup.classList.remove('hidden');
      } else {
        mentionPopup.classList.add('hidden');
      }
    } else {
      mentionPopup.classList.add('hidden');
    }
  });

  // Create Group Modal
  groupAccessRadios.forEach((r) => {
    r.addEventListener('change', () => {
      const isPin = document.querySelector('input[name="groupAccess"]:checked')?.value === 'pin';
      newGroupPinInput.classList.toggle('hidden', !isPin);
    });
  });

  openCreateGroupBtn.addEventListener('click', () => {
    if (currentTab === 'contacts') {
      const cName = prompt(currentLang === 'en' ? 'Contact Name:' : 'Nama Kontak Baru:');
      if (!cName || !cName.trim()) return;
      const cId = prompt(currentLang === 'en' ? 'User ID / IP (optional):' : 'ID User / IP (opsional):') || '';
      const cleanId = cId.trim() || ('manual_' + Date.now());
      knownUsersData.push({ userId: cleanId, name: cName.trim(), avatarUrl: '', platform: 'manual' });
      saveLocalHistory();
      renderConversations();
      showToast(currentLang === 'en' ? 'Contact added' : 'Kontak ditambahkan');
      return;
    }
    newGroupNameInput.value = '';
    newGroupPinInput.value = '';
    newGroupPinInput.classList.add('hidden');
    document.querySelector('input[name="groupAccess"][value="open"]').checked = true;
    pendingGroupAvatarUrl = '';
    groupAvatarPreview.classList.add('hidden');
    groupAvatarPlaceholder.classList.remove('hidden');
    createGroupModal.classList.remove('hidden');
    newGroupNameInput.focus();
  });

  groupAvatarInput.addEventListener('change', async (e) => {
    const file = e.target.files[0];
    if (!file) return;
    try {
      pendingGroupAvatarUrl = await compressAndUploadImage(file, 400);
      groupAvatarPreview.src = pendingGroupAvatarUrl;
      groupAvatarPreview.classList.remove('hidden');
      groupAvatarPlaceholder.classList.add('hidden');
    } catch {
      alert('Gagal upload foto grup.');
    }
  });

  cancelCreateGroupBtn.addEventListener('click', () => createGroupModal.classList.add('hidden'));

  function submitCreateGroup() {
    const gName = newGroupNameInput.value.trim();
    const isPin = document.querySelector('input[name="groupAccess"]:checked')?.value === 'pin';
    const gPin = isPin ? newGroupPinInput.value.trim() : '';
    if (!gName || !ws || ws.readyState !== WebSocket.OPEN) return;
    if (isPin && !gPin) {
      alert(currentLang === 'en' ? 'Please enter a group PIN' : 'Masukkan PIN grup terlebih dahulu');
      return;
    }
    ws.send(JSON.stringify({ type: 'create_group', name: gName, avatarUrl: pendingGroupAvatarUrl, pin: gPin }));
    createGroupModal.classList.add('hidden');
  }
  confirmCreateGroupBtn.addEventListener('click', submitCreateGroup);
  newGroupNameInput.addEventListener('keydown', (e) => { if (e.key === 'Enter') submitCreateGroup(); });

  // Clear Chat History with Confirmation
  clearChatBtn.addEventListener('click', () => {
    const en = currentLang === 'en';
    if (activeRoomId && activeRoomId.startsWith('dm_') && activeTargetUserId) {
      const choice = prompt(
        en
          ? `Options for "${activeRoomTitle.textContent}":\n1. Clear Chat History\n2. Delete Contact`
          : `Pilihan untuk "${activeRoomTitle.textContent}":\n1. Hapus Riwayat Chat\n2. Hapus Kontak`,
        '1'
      );
      if (choice === '2') {
        const okDel = confirm(
          en
            ? `Delete contact "${activeRoomTitle.textContent}" and its chat history?`
            : `Yakin ingin menghapus kontak "${activeRoomTitle.textContent}" beserta riwayat chatnya?`
        );
        if (okDel) {
          hiddenContactIds.add(activeTargetUserId);
          safeSet('chatlan_hidden_contacts', JSON.stringify([...hiddenContactIds]));
          knownUsersData = knownUsersData.filter((u) => u.userId !== activeTargetUserId);
          usersListData = usersListData.filter((u) => u.userId !== activeTargetUserId);
          delete messagesByRoom[activeRoomId];
          saveLocalHistory();
          switchRoom('', '', '', '');
          showToast(en ? 'Contact deleted' : 'Kontak dihapus');
        }
        return;
      }
      if (choice !== '1') return;
    }
    const ok = confirm(
      en
        ? 'Clear all chat history in this conversation?'
        : 'Yakin ingin menghapus semua riwayat chat di obrolan ini?'
    );
    if (ok) {
      messagesByRoom[activeRoomId] = [];
      saveLocalHistory();
      switchRoom(activeRoomId, activeRoomTitle.textContent, typingIndicator.textContent, activeTargetUserId);
    }
  });

  // Settings & Account Description Modal
  function openSettingsModal() {
    settingsAccountName.textContent = myName;
    if (myAvatarUrl) {
      editAvatarPreview.src = myAvatarUrl;
      editAvatarPreview.classList.remove('hidden');
      editAvatarPlaceholder.classList.add('hidden');
    } else {
      editAvatarPreview.classList.add('hidden');
      editAvatarPlaceholder.classList.remove('hidden');
    }
    webSettingsModal.classList.remove('hidden');
  }

  openWebSettingsBtn.addEventListener('click', openSettingsModal);
  myAvatarWrap.addEventListener('click', openSettingsModal);
  closeWebSettingsBtn.addEventListener('click', () => webSettingsModal.classList.add('hidden'));

  editWebNameBtn.addEventListener('click', () => {
    const newFn = prompt(currentLang === 'en' ? 'New First Name:' : 'Nama Depan Baru:', firstName);
    if (newFn === null || !newFn.trim()) return;
    const newLn = prompt(currentLang === 'en' ? 'New Last Name (optional):' : 'Nama Belakang Baru (opsional):', lastName) ?? '';
    const newFull = (newFn.trim() + ' ' + newLn.trim()).trim();
    const ok = confirm(
      currentLang === 'en'
        ? `Confirm changing your name to "${newFull}"?`
        : `Yakin ingin mengganti nama menjadi "${newFull}"?`
    );
    if (ok) {
      firstName = newFn.trim();
      lastName = newLn.trim();
      myName = newFull;
      safeSet('chatlan_fname', firstName);
      safeSet('chatlan_lname', lastName);
      settingsAccountName.textContent = myName;
      renderAvatarElement(myAvatarWrap, myName, myAvatarUrl);
      if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'update_profile', userId, name: myName, avatarUrl: myAvatarUrl }));
      }
      showToast(currentLang === 'en' ? 'Name updated' : 'Nama diperbarui');
    }
  });

  toggleFontSizeBtn.addEventListener('click', () => {
    const next = currentFontSize === 'small' ? 'normal' : (currentFontSize === 'normal' ? 'large' : 'small');
    if (confirm(`Ubah ukuran font chat ke ${next}?`)) {
      currentFontSize = next;
      safeSet('chatlan_font_size', currentFontSize);
      applyThemeAndLang();
    }
  });

  toggleBubbleColorBtn.addEventListener('click', () => {
    const order = ['default', 'pastel_green', 'pastel_purple', 'pastel_peach'];
    const labels = { default: 'Biru', pastel_green: 'Hijau Pastel', pastel_purple: 'Ungu Pastel', pastel_peach: 'Peach Pastel' };
    const next = order[(order.indexOf(currentBubbleColor) + 1) % order.length];
    if (confirm(`Ubah warna gelembung chat ke ${labels[next]}?`)) {
      currentBubbleColor = next;
      safeSet('chatlan_bubble_color', currentBubbleColor);
      applyThemeAndLang();
    }
  });

  if (toggleNotifSoundBtn) {
    toggleNotifSoundBtn.addEventListener('click', () => {
      const next = !currentNotifSound;
      const en = currentLang === 'en';
      const msg = en
        ? (next ? 'Enable notification sound?' : 'Disable notification sound?')
        : (next ? 'Aktifkan nada dering notifikasi?' : 'Nonaktifkan nada dering notifikasi?');
      if (confirm(msg)) {
        currentNotifSound = next;
        safeSet('chatlan_notif_sound', next ? '1' : '0');
        applyThemeAndLang();
      }
    });
  }

  if (toggleNotifVibrateBtn) {
    toggleNotifVibrateBtn.addEventListener('click', () => {
      const next = !currentNotifVibrate;
      const en = currentLang === 'en';
      const msg = en
        ? (next ? 'Enable notification vibration?' : 'Disable notification vibration?')
        : (next ? 'Aktifkan getar notifikasi?' : 'Nonaktifkan getar notifikasi?');
      if (confirm(msg)) {
        currentNotifVibrate = next;
        safeSet('chatlan_notif_vibrate', next ? '1' : '0');
        applyThemeAndLang();
      }
    });
  }

  function openGroupSettings() {
    const grp = groupsListData.find((g) => g.id === activeRoomId);
    if (!grp) return;
    if (grp.avatarUrl) {
      editGroupAvatarPreview.src = grp.avatarUrl;
      editGroupAvatarPreview.classList.remove('hidden');
      editGroupAvatarPlaceholder.classList.add('hidden');
    } else {
      editGroupAvatarPreview.classList.add('hidden');
      editGroupAvatarPlaceholder.classList.remove('hidden');
    }
    const isAdmin = grp.adminId === userId;
    if (btnViewGroupMembersWeb) {
      const mCount = new Set([...(grp.members || []), grp.adminId].filter(Boolean)).size;
      btnViewGroupMembersWeb.textContent = `👥 Lihat Anggota Grup (${mCount})`;
    }
    if (btnDeleteGroupPhotoWeb) btnDeleteGroupPhotoWeb.classList.toggle('hidden', !isAdmin);
    btnInviteMemberWeb.classList.toggle('hidden', !isAdmin);
    if (btnRemoveMemberWeb) btnRemoveMemberWeb.classList.toggle('hidden', !isAdmin);
    if (btnEditGroupPinWeb) btnEditGroupPinWeb.classList.toggle('hidden', !isAdmin);
    btnPromoteAdminWeb.classList.toggle('hidden', !isAdmin);
    groupSettingsModal.classList.remove('hidden');
  }

  headerAvatarWrap.addEventListener('click', openGroupSettings);
  headerTitleWrap.addEventListener('click', openGroupSettings);
  closeGroupSettingsBtn.addEventListener('click', () => groupSettingsModal.classList.add('hidden'));

  editGroupAvatarInput.addEventListener('change', async (e) => {
    const file = e.target.files[0];
    if (!file || !activeRoomId) return;
    if (!confirm('Yakin mengubah foto profil grup ini?')) return;
    try {
      const url = await compressAndUploadImage(file, 400);
      editGroupAvatarPreview.src = url;
      editGroupAvatarPreview.classList.remove('hidden');
      editGroupAvatarPlaceholder.classList.add('hidden');
      if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'update_group', groupId: activeRoomId, avatarUrl: url }));
      }
      showToast('Foto grup diperbarui');
    } catch {
      alert('Gagal upload foto grup.');
    }
  });

  if (btnViewGroupMembersWeb) {
    btnViewGroupMembersWeb.addEventListener('click', () => {
      const grp = groupsListData.find((g) => g.id === activeRoomId);
      if (!grp) return;
      const allCand = [...usersListData, ...knownUsersData];
      const memberIds = [...new Set([...(grp.members || []), grp.adminId].filter(Boolean))];
      const lines = memberIds.map((uid, idx) => {
        const u = allCand.find((x) => x.userId === uid);
        const name = uid === userId ? `${myName} (Saya)` : (u ? u.name : uid);
        const role = uid === grp.adminId ? ' 👑 Admin' : '';
        const plat = uid === userId ? ' • 🌐 Browser' : (u ? (u.platform === 'android' ? ' • 📱 Android' : ' • 🌐 Browser/PC') : '');
        return `${idx + 1}. ${name}${role}${plat}`;
      });
      alert(`Anggota Grup "${grp.name}" (${memberIds.length}):\n\n${lines.join('\n')}`);
    });
  }

  btnRenameGroupWeb.addEventListener('click', () => {
    const grp = groupsListData.find((g) => g.id === activeRoomId);
    if (!grp) return;
    const newName = prompt('Nama grup baru:', grp.name);
    if (newName && newName.trim() && confirm(`Yakin mengubah nama grup menjadi "${newName.trim()}"?`)) {
      if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'update_group', groupId: grp.id, name: newName.trim() }));
      }
      groupSettingsModal.classList.add('hidden');
    }
  });

  if (btnDeleteGroupPhotoWeb) {
    btnDeleteGroupPhotoWeb.addEventListener('click', () => {
      const grp = groupsListData.find((g) => g.id === activeRoomId);
      if (!grp) return;
      if (confirm(`Yakin ingin menghapus foto profil grup "${grp.name}"?`)) {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'update_group', groupId: grp.id, clearAvatar: true }));
        }
        groupSettingsModal.classList.add('hidden');
        showToast('Foto profil grup dihapus');
      }
    });
  }

  if (toggleWebRingtoneBtn) {
    const tones = ['Modern', 'Klasik', 'Lembut'];
    let curTone = safeGet('chatlan_ringtone', 'Modern');
    toggleWebRingtoneBtn.textContent = `🎵 ${curTone}`;
    toggleWebRingtoneBtn.addEventListener('click', () => {
      const next = tones[(tones.indexOf(curTone) + 1) % tones.length];
      if (confirm(`Ubah nada dering notifikasi ke "${next}"?`)) {
        curTone = next;
        safeSet('chatlan_ringtone', curTone);
        toggleWebRingtoneBtn.textContent = `🎵 ${curTone}`;
        playNotificationChime();
      }
    });
  }

  btnInviteMemberWeb.addEventListener('click', () => {
    groupSettingsModal.classList.add('hidden');
    inviteMemberBtn.click();
  });

  if (btnRemoveMemberWeb) {
    btnRemoveMemberWeb.addEventListener('click', () => {
      const grp = groupsListData.find((g) => g.id === activeRoomId);
      if (!grp) return;
      const allCand = [...usersListData, ...knownUsersData];
      const members = (grp.members || [])
        .filter((uid) => uid !== userId)
        .map((uid) => {
          const u = allCand.find((x) => x.userId === uid);
          return { userId: uid, name: u ? u.name : uid };
        });
      if (members.length === 0) {
        alert('Belum ada anggota lain di grup ini.');
        return;
      }
      const listTxt = members.map((m, i) => `${i + 1}. ${m.name}`).join('\n');
      const idxStr = prompt(`Pilih nomor anggota yang ingin dikeluarkan:\n${listTxt}`);
      const idx = parseInt(idxStr, 10) - 1;
      if (!isNaN(idx) && members[idx] && confirm(`Yakin mengeluarkan ${members[idx].name} dari grup "${grp.name}"?`)) {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'remove_from_group', groupId: grp.id, targetUserId: members[idx].userId }));
        }
        groupSettingsModal.classList.add('hidden');
        showToast(`${members[idx].name} dikeluarkan dari grup`);
      }
    });
  }

  if (btnEditGroupPinWeb) {
    btnEditGroupPinWeb.addEventListener('click', () => {
      const grp = groupsListData.find((g) => g.id === activeRoomId);
      if (!grp) return;
      const newPin = prompt('Masukkan PIN baru untuk grup (kosongkan jika ingin Grup Terbuka tanpa PIN):', '');
      if (newPin === null) return;
      const clean = newPin.trim();
      const msg = clean ? `Kunci grup "${grp.name}" dengan PIN baru?` : `Ubah grup "${grp.name}" menjadi Grup Terbuka tanpa PIN?`;
      if (confirm(msg)) {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'update_group', groupId: grp.id, updatePin: true, pin: clean }));
        }
        groupSettingsModal.classList.add('hidden');
        showToast(clean ? 'PIN grup diperbarui' : 'Grup sekarang Terbuka');
      }
    });
  }

  btnPromoteAdminWeb.addEventListener('click', () => {
    const grp = groupsListData.find((g) => g.id === activeRoomId);
    if (!grp || grp.adminId !== userId) return;
    const candidates = [...usersListData, ...knownUsersData].filter((u, idx, arr) =>
      u.userId && u.userId !== userId && arr.findIndex((x) => x.userId === u.userId) === idx
    );
    if (candidates.length === 0) {
      alert('Belum ada user lain.');
      return;
    }
    const listStr = candidates.map((u, i) => `${i + 1}. ${u.name}`).join('\n');
    const choice = prompt(`Pilih nomor user untuk dijadikan Admin grup:\n${listStr}`);
    const idx = parseInt(choice, 10) - 1;
    if (!isNaN(idx) && candidates[idx] && confirm(`Jadikan ${candidates[idx].name} sebagai Admin grup?`)) {
      ws.send(JSON.stringify({ type: 'promote_group_admin', groupId: grp.id, targetUserId: candidates[idx].userId }));
      groupSettingsModal.classList.add('hidden');
      showToast(`${candidates[idx].name} sekarang Admin grup`);
    }
  });

  btnDeleteGroupWeb.addEventListener('click', () => {
    const grp = groupsListData.find((g) => g.id === activeRoomId);
    if (!grp) return;
    if (confirm(`Yakin ingin menghapus grup "${grp.name}" beserta riwayat chatnya?`)) {
      ws.send(JSON.stringify({ type: 'delete_group', groupId: grp.id }));
      groupSettingsModal.classList.add('hidden');
    }
  });

  editAvatarInput.addEventListener('change', async (e) => {
    const file = e.target.files[0];
    if (!file) return;
    try {
      myAvatarUrl = await compressAndUploadImage(file, 400);
      safeSet('chatlan_avatar', myAvatarUrl);
      editAvatarPreview.src = myAvatarUrl;
      editAvatarPreview.classList.remove('hidden');
      editAvatarPlaceholder.classList.add('hidden');
      renderAvatarElement(myAvatarWrap, myName, myAvatarUrl);
      if (ws && ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'update_profile', userId, name: myName, avatarUrl: myAvatarUrl }));
      }
      showToast('Foto profil diperbarui');
    } catch {
      alert('Gagal upload foto profil.');
    }
  });

  settingsCopyUrlBtn.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(window.location.origin);
      settingsCopyUrlBtn.textContent = currentLang === 'en' ? 'Copied!' : 'Disalin!';
      setTimeout(() => (settingsCopyUrlBtn.textContent = currentLang === 'en' ? 'Copy' : 'Salin'), 1500);
    } catch {}
  });

  toggleThemeBtn.addEventListener('click', () => {
    const next = currentTheme === 'light' ? 'dark' : 'light';
    if (confirm(next === 'light' ? 'Ubah tema ke Light Mode?' : 'Ubah tema ke Dark Mode?')) {
      currentTheme = next;
      safeSet('chatlan_theme', currentTheme);
      applyThemeAndLang();
    }
  });

  toggleLangBtn.addEventListener('click', () => {
    const next = currentLang === 'en' ? 'id' : 'en';
    if (confirm(next === 'en' ? 'Switch language to English?' : 'Ubah bahasa ke Bahasa Indonesia?')) {
      currentLang = next;
      safeSet('chatlan_lang', currentLang);
      applyThemeAndLang();
      renderConversations();
    }
  });

  toggleWebAppearanceBtn.addEventListener('click', () => {
    const isHidden = webAppearanceBody.classList.toggle('hidden');
    webAppearanceChevron.textContent = isHidden ? '▸' : '▾';
  });

  setWebPinBtn.textContent = safeGet('chatlan_app_pin', '') ? 'PIN Aktif' : 'Atur PIN';
  setWebPinBtn.addEventListener('click', () => {
    const newPin = prompt('Masukkan PIN 4-6 angka (kosongkan untuk menonaktifkan):', '');
    if (newPin === null) return;
    const clean = newPin.trim();
    if (confirm(clean ? 'Aktifkan kunci PIN aplikasi?' : 'Nonaktifkan kunci PIN aplikasi?')) {
      safeSet('chatlan_app_pin', clean);
      setWebPinBtn.textContent = clean ? 'PIN Aktif' : 'Atur PIN';
      showToast(clean ? 'PIN keamanan aktif' : 'PIN dinonaktifkan');
    }
  });

  toggleWebGuideBtn.addEventListener('click', () => {
    const isHidden = webGuideBody.classList.toggle('hidden');
    webGuideChevron.textContent = isHidden ? '▸' : '▾';
  });

  toggleWebNetworkBtn.addEventListener('click', () => {
    const isHidden = webNetworkBody.classList.toggle('hidden');
    webNetworkChevron.textContent = isHidden ? '▸' : '▾';
  });

  reconnectWsBtn.addEventListener('click', () => {
    connectWebSocket();
    showToast('Menyambung ulang...');
  });

  closeLightboxBtn.addEventListener('click', () => lightboxModal.classList.add('hidden'));
  lightboxModal.addEventListener('click', (e) => {
    if (e.target === lightboxModal) lightboxModal.classList.add('hidden');
  });
})();
