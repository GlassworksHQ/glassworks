import { recognizedBuild } from '../worker/public/install-stats.mjs';

// Profiles only expand to reviewed script ids. Links pin that expansion, so editing a profile never changes
// what an owner was asked to do. Each is a separate pass, often on a different day or in a different mode.
export const profiles = {
  intake: {
    title: 'Intake and baseline',
    steps: ['model', 'usage', 'attendance', 'computer', 'power', 'port', 'baseline', 'usb'],
  },
  quick: { title: 'Short Android connection', steps: ['adb-started', 'adb-version', 'adb-platform'] },
  android: {
    title: 'Stock Android',
    steps: [
      'adb-version',
      'adb-platform',
      'adb-build',
      'adb-memory',
      'adb-display',
      'adb-features',
      'adb-boot',
      'adb-policy',
      'adb-apps',
      'adb-sensors',
      'adb-partitions',
    ],
  },
  hardware: {
    title: 'Hardware inventory',
    steps: [
      'adb-inputs',
      'adb-lights',
      'adb-sensors',
      'adb-features',
      'adb-display',
      'adb-density',
      'adb-power',
      'adb-thermal',
    ],
  },
  policy: {
    title: 'Boot policy by stage',
    steps: ['early-boot', 'loader-policy', 'approved-path', 'adb-boot', 'adb-slot', 'adb-enforcement'],
  },
  recovery: {
    title: 'Recovery observations',
    steps: ['usage', 'attendance', 'entry', 'fallback', 'usb', 'fastboot', 'rockusb', 'fel', 'serial'],
  },
  backup: {
    title: 'Stock copy and recovery',
    steps: ['fallback', 'copy-scope', 'copy-proof', 'restore-proof', 'observed-state'],
  },
  trial: {
    title: 'Kiln beta test',
    steps: ['trial-stage', 'trial-read', 'trial-write', 'trial-undo', 'observed-state'],
  },
  peripherals: {
    title: 'Physical features',
    steps: ['screen-test', 'input-test', 'audio-test', 'sensor-test', 'radio-state', 'observed-state'],
  },
  installed: {
    title: 'After installation',
    steps: [
      'adb-started',
      'adb-version',
      'adb-home',
      'adb-services',
      'adb-display',
      'adb-power',
      'physical',
      'observed-state',
    ],
  },
  undo: {
    title: 'After Undo',
    steps: [
      'restore-proof',
      'original-settings',
      'adb-started',
      'adb-home',
      'adb-services',
      'physical',
      'observed-state',
    ],
  },
  handback: {
    title: 'Return to the owner',
    steps: [
      'attendance',
      'adb-started',
      'adb-home',
      'adb-services',
      'temporary-apps',
      'original-settings',
      'radio-state',
      'physical',
      'observed-state',
    ],
  },
};

const testChoices = ['Passed', 'Partly working', 'Failed', 'Not tested'];
const logged = ['Reported', 'Not recorded'];
export const observations = {
  attendance: [
    'Owner availability',
    ['At the panel', 'Remote only', 'No one on site', 'Unknown'],
    'Can someone reach this device now?',
    'An unanswered or remote-only bench is unsuitable for a restart.',
  ],
  baseline: [
    'Starting state',
    ['Stock home screen', 'Glassworks dashboard', 'Other working app', 'Startup logo', 'Blank screen', 'Unknown'],
    'What is on the screen before the check?',
    'Use what you can see. Keep any account or home details private.',
  ],
  'early-boot': [
    'Early boot authentication',
    ['Enabled', 'Disabled', 'Unknown'],
    'What is known about early boot authentication?',
    'Use existing board documentation or an observed boot message. An Android lock flag cannot answer this.',
  ],
  'loader-policy': [
    'Bootloader policy',
    ['Locked', 'Unlocked', 'Unknown'],
    'What did the bootloader itself report?',
    'Only record an existing observation. Leave unknown if all you have is an Android property.',
  ],
  'approved-path': [
    'Permitted path',
    ['App only', 'Supported recovery', 'Confirmed RAM-only test', 'Verified installer', 'None established'],
    'Which supported path has evidence?',
    'A separate RAM test does not prove a persistent install or permission to change signed storage.',
  ],
  entry: [
    'Recovery observed',
    ['Normal Android', 'Fastboot', 'RockUSB Loader', 'MaskROM', 'FEL', 'Serial only', 'No device', 'Unknown'],
    'Which mode did you actually observe?',
    'A button label, connector or requested reboot does not prove the device changed modes.',
  ],
  fallback: [
    'Way back',
    ['Tested on this revision', 'Documented only', 'Unavailable', 'Unknown'],
    'Is there a proven way back?',
    'Keep a documented method separate from a recovery that was actually tested on this board.',
  ],
  'copy-scope': [
    'Stock copy coverage',
    ['All intended targets', 'Some targets', 'No stock copy', 'Unknown'],
    'What does your local backup cover?',
    'Keep all images and checksum files on your own computer. Do not select any account or private data.',
  ],
  'copy-proof': [
    'Stock file comparison',
    ['Match', 'Differ', 'Single read only', 'Not checked'],
    'Did two independent reads match?',
    'Compare the original reads locally. Matching files alone do not prove complete coverage or a working restore.',
  ],
  'trial-stage': [
    'Last Kiln step',
    ['Your turn', 'In progress', 'Stopped', 'Complete', 'Unknown'],
    'How did the last recorded Kiln step end?',
    'Use the last step in your saved test. A completed step does not prove the whole install worked.',
  ],
  'trial-read': [
    'Matching boot reads',
    logged,
    'Did Kiln report matching boot reads?',
    'Use only the saved test report. Skip this if you have no record.',
  ],
  'trial-write': [
    'Verified write reported',
    logged,
    'Did Kiln verify a write?',
    'A verified write covers only the named target. Keep the original test report locally.',
  ],
  'trial-undo': [
    'Verified restore reported',
    logged,
    'Did Kiln verify a restore?',
    'Only record an existing result. Check normal startup separately.',
  ],
  'screen-test': [
    'Display check',
    testChoices,
    'Does the screen look right?',
    'Consider brightness, orientation, legibility and visible controls.',
  ],
  'input-test': [
    'Input check',
    testChoices,
    'Does touch respond as expected?',
    'Use the existing display. Avoid controls that operate connected equipment.',
  ],
  'audio-test': [
    'Audio check',
    testChoices,
    'Did audio work?',
    'Only report what you heard. An audio service can be present without working speakers.',
  ],
  'sensor-test': [
    'Sensor check',
    testChoices,
    'Did the expected sensors work?',
    'Use existing observations. Leave out readings and location details.',
  ],
  'radio-state': [
    'Radio on return',
    ['Unchanged', 'Restored', 'Changed', 'Not present', 'Not checked'],
    'Is the radio in its original mode?',
    'Use what you already know. Do not change the radio or share network details.',
  ],
  'restore-proof': [
    'Recovery outcome',
    [
      'Read-back matched and stock started',
      'Read-back matched only',
      'Stock started only',
      'Verification failed',
      'Not tested',
    ],
    'What did you actually verify after restoration?',
    'Keep a successful write, matching read-back and the owner seeing stock startup separate. Do not run a restore just to answer.',
  ],
  'original-settings': [
    'Settings on return',
    ['Preserved', 'Changed', 'Not checked'],
    'Are the original settings intact?',
    'Only report the outcome. Never include the settings themselves.',
  ],
  'temporary-apps': [
    'Temporary apps',
    ['Removed', 'None installed', 'Still present', 'Unknown'],
    'Are test apps gone?',
    'Check the normal launcher and any test apps you used. This step will not uninstall anything.',
  ],
  physical: [
    'Physical checks',
    testChoices,
    'Did the expected physical features work?',
    'Only use existing observations of display, touch, audio or sensors. This step does not operate a relay or appliance.',
  ],
  'observed-state': [
    'Final device state',
    [
      'Stock home screen',
      'Glassworks dashboard',
      'Other working app',
      'Startup logo',
      'Recovery screen',
      'Blank screen',
      'Disconnected',
      'Unknown',
    ],
    'What state did you leave the device in?',
    'Record what is on screen now. A successful command is not proof of a working home screen.',
  ],
};

const values =
  (...set) =>
  (value) =>
    set.includes(value) && value;
const binary = (value) => (value === '1' ? 'Yes' : value === '0' ? 'No' : undefined);
const listCount = (pattern, unit) => (value) => {
  if (!value || /denied|not found|no such file|error/i.test(value)) return;
  const n = value.split(/\s+/).filter((item) => pattern.test(item)).length;
  return n > 0 && n <= 256 ? n + ' ' + unit : undefined;
};
const service = (name) => (value) =>
  value === 'Service ' + name + ': found'
    ? 'Found'
    : value === 'Service ' + name + ': not found'
      ? 'Missing'
      : undefined;

function home(value) {
  const component = value.split(/\r?\n/).at(-1);
  if (!/^[\w.]+\/[\w.$]+$/.test(component)) return;
  if (component.startsWith('dev.glassworks.')) return 'Glassworks';
  if (component.startsWith('android/')) return 'System chooser';
  return 'Other home app';
}

export const bringupFields = {
  'adb-build': [
    ['Build type', 'getprop ro.build.type', values('user', 'userdebug', 'eng')],
    ['OS build ID', 'getprop ro.build.id', recognizedBuild],
    ['Firmware version', 'getprop ro.build.display.id', recognizedBuild],
    ['Product version', 'getprop ro.product.version', recognizedBuild],
    ['Incremental build', 'getprop ro.build.version.incremental', recognizedBuild],
    ['Security patch', 'getprop ro.build.version.security_patch', (v) => /^20\d\d-\d\d-\d\d$/.test(v) && v],
  ],
  'adb-lamy': [['Device firmware', 'getprop ro.product.lamy.version', recognizedBuild]],
  'adb-mirror': [['Mirror firmware', 'getprop vendor.mirror.version', recognizedBuild]],
  'adb-started': [['Startup complete', 'getprop sys.boot_completed', binary]],
  'adb-slot': [['Android slot', 'getprop ro.boot.slot_suffix', values('_a', '_b')]],
  'adb-enforcement': [['SELinux', 'getenforce', values('Enforcing', 'Permissive', 'Disabled')]],
  'adb-inputs': [['Input devices', 'ls /dev/input', listCount(/^event\d{1,3}$/, 'event nodes')]],
  'adb-lights': [['Backlights', 'ls /sys/class/backlight', listCount(/^[a-zA-Z0-9._-]{1,80}$/, 'entries')]],
  'adb-thermal': [['Thermal zones', 'ls /sys/class/thermal', listCount(/^thermal_zone\d{1,3}$/, 'zones')]],
  'adb-density': [['Display density', 'wm density', (v) => /^Physical density: (\d{2,4})\r?$/m.exec(v)?.[1]]],
  'adb-power': [
    [
      'Battery present',
      'dumpsys battery',
      (v) => {
        const present = /^\s*present:\s*(true|false)\s*$/m.exec(v)?.[1];
        return present === 'true' ? 'Yes' : present === 'false' ? 'No' : undefined;
      },
    ],
  ],
  'adb-home': [
    [
      'Home app',
      'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME',
      home,
    ],
  ],
  'adb-services': [
    ['Audio service', 'service check audio', service('audio')],
    ['Audio policy', 'service check media.audio_policy', service('media.audio_policy')],
    ['Audio mixer', 'service check media.audio_flinger', service('media.audio_flinger')],
    ['ADB service', 'getprop init.svc.adbd', values('running', 'stopped', 'restarting')],
  ],
};
