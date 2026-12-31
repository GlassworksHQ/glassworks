import { useKilnT } from '../i18n/kiln';

export function GuideControls({ labels, beat, playing, onSeek, onToggle, onReplay }: {
  labels: string[];
  beat: number;
  playing: boolean;
  onSeek: (index: number) => void;
  onToggle: () => void;
  onReplay: () => void;
}) {
  const t = useKilnT();
  return (
    <div className="guide-controls" role="group" aria-label={t('recovery.controls')}>
      <div className="guide-track">
        {labels.map((label, i) => (
          <button key={i} type="button" aria-label={t('recovery.show', { label })} title={label}
            aria-current={beat === i ? 'step' : undefined} onClick={() => { onSeek(i); }} />
        ))}
      </div>
      <button type="button" className="guide-toggle" onClick={onToggle} aria-label={playing ? t('recovery.pause') : t('recovery.play')}>
        <svg width="16" height="16" viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
          <path d={playing ? 'M3 2h3v12H3zM10 2h3v12h-3z' : 'M3 1l11 7-11 7z'} />
        </svg>
      </button>
      <span>{labels[beat]}</span>
      <button type="button" className="guide-toggle" aria-label={t('recovery.replay')} onClick={onReplay}>
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M3 4v6h6M3 10a9 9 0 1 1 2 8" />
        </svg>
      </button>
    </div>
  );
}
