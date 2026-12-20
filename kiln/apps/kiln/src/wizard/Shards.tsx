import { useState } from 'react';
import { Foot } from '../components/Nav';
import { useLanguage, useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import type { StandardSession } from '../standard/session';
import type { Setup } from './state';
import photos from './photos.png';
import intercom from './intercom.png';
import s from './Shards.module.css';

export function Shards({ setup, steps, busy }: {
  setup: Extract<Setup, { phase: 'shards' }>;
  steps: Pick<StandardSession, 'click' | 'installShards'>;
  busy: boolean;
}) {
  const [selected, setSelected] = useState<string[]>([]);
  const t = useKilnT();
  const tx = useText();
  const { lang } = useLanguage();
  const list = new Intl.ListFormat(lang);
  const disabled = busy || setup.busy;
  const names = setup.shards.filter((card) => selected.includes(card.id)).map((card) => card.name);
  const uses = (key: string) => {
    switch (key) {
      case 'network': return t('shards.network');
      case 'microphone': return t('shards.microphone');
      case 'speaker': return t('shards.speaker');
      default: return key;
    }
  };

  return (
    <section className={`card ${s.store}`} aria-labelledby="h">
      <h2 id="h">{t('shards.title')}</h2>
      <p className="lede">{t('shards.lede')}</p>
      <div className={s.catalog}>
        {setup.shards.map(({ id, name, description, uses: permissions }) => {
          const image = id === 'photos' ? photos : id === 'intercom' ? intercom : undefined;
          const on = selected.includes(id);
          return (
            <button key={id} type="button" aria-pressed={on} disabled={disabled}
              onClick={() => { setSelected(on ? selected.filter((x) => x !== id) : [...selected, id]); }}>
              {image && <img src={image.src} alt=""/>}
              <span className={s.shardName}>{name}<span>{on ? t('shards.selected') : t('shards.add')}</span></span>
              <span className={s.about}>{description}</span>
              {permissions.length > 0 && <span className={s.uses}>{t('shards.uses', { list: list.format(permissions.map(uses)) })}</span>}
            </button>
          );
        })}
      </div>
      <p className={s.note}>{t('shards.configure')}</p>
      {setup.error && <p className="status err" role="alert">{tx(setup.error)}</p>}
      {setup.busy && <p className="status work" role="status">{t('shards.installing')}</p>}
      <Foot busy={disabled}>
        <span/>
        <button type="button" className="btn ember" disabled={disabled}
          onClick={() => void steps.click('shards', () => steps.installShards(selected))}>
          {names.length === 0 ? t('shards.skip') : names.length === 1 && names[0] !== undefined ? t('shards.install', { name: names[0] }) : t('shards.installMany', { count: names.length })}
        </button>
      </Foot>
    </section>
  );
}
