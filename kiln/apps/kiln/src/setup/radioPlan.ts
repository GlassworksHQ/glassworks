// After the radio role is applied: what to do in Home Assistant to use it. Shared by Kiln's wizard (over
// USB) and the panel's own setup page (over the LAN, #34), so it imports nothing heavier than types.
import { setupText as t } from '../i18n/setup';
import type { RadioPlan, RadioStep } from '../wizard/state';

/**
 * The first Glassworks that gets the Thread network from Home Assistant itself (#49: Get it from Home
 * Assistant on the panel, Join Home Assistant's Thread network on its device page). #49 came after
 * v0.4.3 (versionCode 403), so the next release is the first to have it. The radio pane's frames run
 * that version line.
 */
export const THREAD_FROM_HA = 404;

/** Glassworks on the panel, from `dumpsys package`: what the Thread step can ask of it. */
export interface PanelApp { version?: string; code?: number }

/**
 * After the radio role is applied: what to do in Home Assistant to use it, per mode (the radio pane's
 * docs/radio.md, in its frame). Undefined when there is nothing to do (Off). `app`: the installed Glassworks, which decides how the
 * Thread router gets its network.
 */
export function radioPlan(mode: string, panelIp: string | undefined, haUrl: string, allowed: string | undefined, app: PanelApp = {}): RadioPlan | undefined {
  const ip = panelIp ?? '<panel IP>'; // a place to fill in, when the panel hasn't said
  const ha = haUrl ? new URL(haUrl).origin : '';
  const zhaAdd = ha ? `${ha}/config/zha/add` : 'https://my.home-assistant.io/redirect/integration/?domain=zha';
  // Home Assistant's own pages when the panel knows its address (frontend 2026.11), else My Home Assistant.
  const otbrAdd = ha ? `${ha}/config/integrations/dashboard/add?domain=otbr` : 'https://my.home-assistant.io/redirect/config_flow_start/?domain=otbr';
  const threadPage = ha ? `${ha}/config/thread` : 'https://my.home-assistant.io/redirect/integration/?domain=thread';
  const esphome = ha ? `${ha}/config/integrations/integration/esphome` : 'https://my.home-assistant.io/redirect/integration/?domain=esphome';
  const joining: RadioStep = { title: t('radioPlan.watch.title'), body: t('radioPlan.watch.body') };
  const plans: Record<string, RadioPlan> = {
    zigbee_tcp: {
      title: t('radioPlan.zigbee.title'), lead: t('radioPlan.zigbee.lead'),
      steps: [
        { title: t('radioPlan.zigbee.add.title'), body: t('radioPlan.zigbee.add.body'),
          kv: [[t('radioPlan.zigbee.add.radioType'), 'EZSP'], [t('radioPlan.zigbee.add.serialPath'), `socket://${ip}:6638`, true], [t('radioPlan.zigbee.add.portSpeed'), t('radioPlan.zigbee.add.portSpeedValue')]],
          link: 'https://my.home-assistant.io/redirect/config_flow_start/?domain=zha' },
        { title: t('radioPlan.zigbee.pair.title'), body: t('radioPlan.zigbee.pair.body'), link: zhaAdd },
        { title: t('radioPlan.zigbee.z2m.title'), body: t('radioPlan.zigbee.z2m.body'),
          kv: [['adapter', 'ember'], ['port', `tcp://${ip}:6638`, true]] },
      ],
    },
    thread: {
      title: t('radioPlan.thread.title'), lead: t('radioPlan.thread.lead'),
      steps: [
        { title: t('radioPlan.thread.add.title'), body: t('radioPlan.thread.add.body'),
          kv: [['URL', `http://${ip}:8081`, true]], link: otbrAdd },
      ],
    },
    zigbee_router: {
      title: t('radioPlan.zigbeeRouter.title'), lead: t('radioPlan.zigbeeRouter.lead'),
      steps: [
        { title: t('radioPlan.zigbeeRouter.open.title'), body: t('radioPlan.zigbeeRouter.open.body'), link: zhaAdd },
        { title: t('radioPlan.zigbeeRouter.join.title'), body: t('radioPlan.zigbeeRouter.join.body') },
      ],
    },
    thread_router: (app.code ?? 0) >= THREAD_FROM_HA ? {
      title: t('radioPlan.threadRouter.title'), lead: t('radioPlan.threadRouter.lead'),
      steps: [
        { title: t('radioPlan.threadRouter.get.title'), body: t('radioPlan.threadRouter.get.body'),
          link: esphome, primary: t('radioPlan.threadRouter.get.open') },
        { ...joining, body: t('radioPlan.threadRouter.watch.body') },
      ],
    } : {
      title: t('radioPlan.threadRouter.title'),
      lead: app.version ? t('radioPlan.threadRouter.old.lead', { version: app.version }) : t('radioPlan.threadRouter.old.leadNoVersion'),
      steps: [joining],
      more: [
        { title: t('radioPlan.threadRouter.dataset.title'), body: t('radioPlan.threadRouter.dataset.body'),
          link: esphome,
          how: { title: t('radioPlan.threadRouter.dataset.how.title'), body: t('radioPlan.threadRouter.dataset.how.body'), link: threadPage, linkText: t('radioPlan.threadRouter.dataset.how.link') } },
      ],
    },
  };
  const plan = plans[mode];
  if (!plan) return undefined;
  // Helper v3 firewall: the radio's ports only open to Home Assistant, once it has added the panel.
  if ((mode === 'zigbee_tcp' || mode === 'thread') && allowed === '') {
    return { ...plan, steps: [{ title: t('radioPlan.addPanel.title'), body: t('radioPlan.addPanel.body'),
      link: 'https://my.home-assistant.io/redirect/integrations/' }, ...plan.steps] };
  }
  return plan;
}
