// Ready-made steps, taken from the bring-ups that worked. The browser form and
// the paired AI share this list. Each one still needs the owner's approval.
export const steps = [
  {
    id: 'adb-identity',
    name: 'Identify the device',
    transport: 'adb',
    impact: 'read-only',
    title: 'Identify the device',
    explanation: 'Reads the model, Android version, security patch and build type. Nothing changes.',
    commands: [
      'getprop ro.product.model',
      'getprop ro.board.platform',
      'getprop ro.build.version.release',
      'getprop ro.build.version.sdk',
      'getprop ro.build.version.security_patch',
      'getprop ro.build.type',
    ],
  },
  {
    id: 'adb-started',
    name: 'Has Android finished starting?',
    transport: 'adb',
    impact: 'read-only',
    title: 'Check Android startup',
    explanation: 'Reads the startup flag. A value of 1 means Android finished starting.',
    commands: ['getprop sys.boot_completed'],
  },
  {
    id: 'adb-privileges',
    name: 'Privileges and boot security',
    transport: 'adb',
    impact: 'read-only',
    title: 'Check privileges and boot security',
    explanation: 'Shows which user ADB runs as, the SELinux mode and whether verified boot is locked. Nothing changes.',
    commands: ['id', 'getenforce', 'getprop ro.boot.verifiedbootstate', 'getprop ro.boot.flash.locked'],
  },
  {
    id: 'adb-partitions',
    name: 'List partitions',
    transport: 'adb',
    impact: 'read-only',
    title: 'List partitions',
    explanation: 'Lists partition names and sizes, so we can plan backups. Reads no partition contents.',
    commands: ['ls -l /dev/block/by-name', 'cat /proc/partitions'],
  },
  {
    id: 'adb-screenshot',
    name: 'Take a screenshot',
    transport: 'adb',
    impact: 'read-only',
    title: 'Take a screenshot',
    explanation: 'Captures what is on the panel right now and shares it here. Close anything private first.',
    commands: ['screencap-blob'],
  },
  {
    id: 'adb-owner',
    name: 'Who controls the home screen?',
    transport: 'adb',
    impact: 'read-only',
    title: 'Check the device owner and home app',
    explanation: 'Shows which app manages the device and which one opens as the home screen.',
    commands: [
      'dpm list-owners',
      'settings get secure user_setup_complete',
      'cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN',
    ],
  },
  {
    id: 'adb-loader',
    name: 'Restart into the bootloader',
    transport: 'adb',
    impact: 'ram-only',
    title: 'Restart into the bootloader',
    explanation:
      'Restarts the panel into its bootloader. The screen may go dark, and you will be asked to connect again. Unplugging and plugging it back in returns to normal.',
    commands: ['reboot:bootloader'],
  },
  {
    id: 'rockusb-info',
    name: 'Chip and storage size',
    transport: 'rockusb',
    impact: 'read-only',
    title: 'Read the chip and storage size',
    explanation: 'Reads the chip model and how big its storage is. The screen stays black in this mode.',
    commands: ['info'],
  },
  {
    id: 'rockusb-gpt',
    name: 'Partition table',
    transport: 'rockusb',
    impact: 'read-only',
    title: 'Read the partition table',
    explanation: 'Reads the list of partitions, not what is in them.',
    commands: ['gpt'],
  },
  {
    id: 'rockusb-loader',
    name: 'Back up the bootloader',
    transport: 'rockusb',
    impact: 'read-only',
    title: 'Back up the bootloader',
    explanation:
      'Copies the 4 MiB bootloader area, checks it and shares it here. We always keep this before changing anything.',
    commands: ['read-blob 0x4000 0x2000'],
  },
  {
    id: 'fastboot-product',
    name: 'Identify in Fastboot',
    transport: 'fastboot',
    impact: 'read-only',
    title: 'Identify the panel in Fastboot',
    explanation: 'Reads the product name, the lock state and the active slot.',
    commands: ['getvar product', 'getvar unlocked', 'getvar current-slot'],
  },
  {
    id: 'serial-version',
    name: 'Bootloader version and storage',
    transport: 'serial',
    impact: 'read-only',
    title: 'Read the bootloader version',
    explanation: 'Only approve this at a U-Boot prompt. It prints the version, the board details and the storage chip.',
    commands: ['version', 'bdinfo', 'mmc info'],
  },
  {
    id: 'serial-interrupt',
    name: 'Stop what is running (Ctrl+C)',
    transport: 'serial',
    impact: 'ram-only',
    title: 'Return to the prompt',
    explanation: 'Sends Ctrl+C to stop the current command and return to the prompt.',
    commands: ['Ctrl+C'],
  },
  {
    id: 'fel-version',
    name: 'Allwinner chip version',
    transport: 'fel',
    impact: 'read-only',
    title: 'Identify the chip in FEL mode',
    explanation: 'Reads the chip ID in recovery mode. Nothing on the panel changes.',
    commands: ['version'],
  },
];

// Things only a person in the room can do or see.
export const asks = [
  {
    id: 'setup',
    name: 'Which computer and browser?',
    check: 'physical',
    reason:
      'What computer are you on (Windows, Mac or Linux), and which browser? Device controls need desktop Chrome or Edge.',
  },
  {
    id: 'label',
    name: 'Photo of the label',
    check: 'photo',
    reason:
      'Please share a photo of the model label. Cover the serial number, MAC address and any QR code before you take it.',
  },
  {
    id: 'board',
    name: 'Photo of the board',
    check: 'photo',
    reason:
      'Please share a sharp, well-lit photo of the circuit board, straight on. Unplug the power first. Cover any stickers with serial numbers.',
  },
  {
    id: 'screen',
    name: 'What is on the screen?',
    check: 'physical',
    reason: 'What does the panel show right now? Describe any text, logo or light, even if the screen is black.',
  },
  {
    id: 'replug',
    name: 'Unplug and plug back in',
    check: 'physical',
    reason:
      'Please unplug the USB cable and the power, wait ten seconds, then plug the power back in, and the USB cable after it. Tell me what appears.',
  },
  {
    id: 'loader',
    name: 'Enter Loader mode',
    check: 'physical',
    reason:
      'With the panel unplugged, hold the reset or pinhole button. Keep holding it while you plug in USB, then let go after three seconds. A black screen is expected here.',
  },
];
