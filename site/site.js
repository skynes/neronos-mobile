'use strict';

const languageKey = 'neronos-language-v1';
const languages = document.querySelector('.languages');
const translations = Array.from(document.querySelectorAll('[data-en]'), element => ({
  element, ru: element.textContent, en: element.dataset.en,
}));

const requestedDevice = new URLSearchParams(location.search).get('device');
const codename = /^[a-z0-9][a-z0-9_-]{0,47}(?: variant[0-9]+)?$/i.test(requestedDevice || '') ? requestedDevice : '';
const promptText = document.querySelector('#install-prompt');
const feedback = document.querySelector('#copy-feedback');
const copyButton = document.querySelector('#copy-install');
let devices;

function showCompatibility(locale) {
  if (!codename) return;
  const russian = locale === 'ru';
  const status = document.querySelector('#install-status');
  const device = devices?.[codename];
  if (device?.status === 'testing') {
    status.textContent = russian ? `${device.name}: тестируем, публичного образа пока нет.` : `${device.name}: in testing, no public image yet.`;
  } else {
    status.textContent = russian ? `${codename}: доступность сборки NeronOS не подтверждена.` : `${codename}: no confirmed NeronOS build.`;
  }
}

function selectLanguage(preference) {
  const detected = navigator.languages.map(value => value.split('-')[0]).find(value => ['ru', 'en'].includes(value));
  const locale = ['ru', 'en'].includes(preference) ? preference : detected || 'en';
  document.documentElement.lang = locale;
  for (const entry of translations) entry.element.textContent = entry[locale];
  feedback.textContent = '';
  if (codename) promptText.textContent += (locale === 'ru' ? ' Выбрано в каталоге: ' : ' Catalog selection: ') + codename + '.';
  showCompatibility(locale);
  for (const button of languages.children) button.setAttribute('aria-pressed', button.lang === locale);
  document.title = `NeronOS — ${document.querySelector('.tagline').textContent}`;
}

let preference;
try { preference = localStorage.getItem(languageKey); } catch {}
selectLanguage(preference);
languages.hidden = false;
copyButton.hidden = false;
copyButton.addEventListener('click', async () => {
  const russian = document.documentElement.lang === 'ru';
  try {
    await navigator.clipboard.writeText(promptText.textContent);
    feedback.textContent = russian ? 'Скопировано. Вставьте сообщение в чат.' : 'Copied. Paste the message into your chat.';
  } catch {
    window.getSelection()?.selectAllChildren(promptText);
    feedback.textContent = russian ? 'Скопируйте выделенный текст вручную.' : 'Copy the selected text manually.';
  }
});
if (codename && location.protocol !== 'file:') {
  fetch('devices.json', { cache: 'no-cache' }).then(async response => {
    if (!response.ok) return;
    const manifest = await response.json();
    if (manifest.schema !== 1) return;
    devices = manifest.devices;
    showCompatibility(document.documentElement.lang);
  }).catch(() => {});
}
languages.addEventListener('click', event => {
  const button = event.target.closest('button');
  if (!button) return;
  selectLanguage(button.lang);
  try { localStorage.setItem(languageKey, button.lang); } catch {}
});
window.addEventListener('storage', event => {
  if (event.key === languageKey || event.key === null) selectLanguage(event.newValue);
});

const commands = document.querySelectorAll('[data-command]');
const answer = document.querySelector('.answer');
const replies = document.querySelector('[role="status"]');
const scoreboard = document.querySelector('#scoreboard');
const players = scoreboard.querySelectorAll('.scores button');

for (const player of players) {
  const score = player.querySelector('strong');
  player.addEventListener('click', () => {
    score.textContent = Number(score.textContent) + 1;
  });
}
scoreboard.querySelector('.text-link').addEventListener('click', () => {
  for (const player of players) player.querySelector('strong').textContent = '0';
});

function showReply(name) {
  for (const reply of replies.children) reply.hidden = reply.id !== name;
  scoreboard.hidden = name !== 'studio';
  const selected = answer.previousElementSibling;
  const message = selected.getBoundingClientRect();
  const bounds = answer.getBoundingClientRect();
  if (bounds.top >= message.bottom && (message.top < 0 || bounds.bottom - message.top > window.innerHeight - 40)) {
    selected.scrollIntoView({ block: 'start' });
  } else if (bounds.top < 0 || bounds.bottom > window.innerHeight) {
    answer.scrollIntoView({ block: 'nearest' });
  }
}

for (const button of commands) {
  button.hidden = false;
  button.setAttribute('aria-controls', answer.id);
  button.setAttribute('aria-pressed', button.dataset.command === 'battery');
  button.addEventListener('click', () => {
    for (const command of commands) command.setAttribute('aria-pressed', command === button);
    button.after(answer);
    showReply(button.dataset.command);
  });
}
commands[0].after(answer);
