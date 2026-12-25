// A made-up icon set (MIT, our own shapes) for the island's ha-icon (island-detect.e2e.test.mjs), registered as the real
// ones are: `vts` in window.customIcons, its paths in a file of their own that it imports when one is asked for (as
// custom-brand-icons does), and `vts-old` in window.customIconsets.
window.customIcons = window.customIcons || {};
window.customIcons.vts = {
  getIcon: async (name) => {
    if (name === 'broken') throw new Error('made up');
    return (await import('./test-icon-set-paths.js')).default[name] || '';
  },
};
window.customIconsets = window.customIconsets || {};
window.customIconsets['vts-old'] = async () => ({ path: 'M0 0h24v24z' });
