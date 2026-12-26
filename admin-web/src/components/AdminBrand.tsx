import { useI18n } from '../i18n';

// Brand mark only: used by the lockup and by the decorative sign-in panel,
// which must not repeat the product name as a second text node.
export function AdminBrandMark({ size = 28 }: { size?: number }) {
  return (
    <svg
      className="brand-mark"
      viewBox="0 0 32 32"
      width={size}
      height={size}
      aria-hidden="true"
      focusable="false"
    >
      <path
        className="brand-tile"
        d="M12,0 H20 A12,12 0,0 1,32,12 V20 A12,12 0,0 1,20,32 H3 A3,3 0,0 1,0,29 V12 A12,12 0,0 1,12,0 Z"
      />
      <path
        className="brand-glyph"
        transform="scale(0.2962963)"
        d="M24 20H36L64 60V20H80V84H66L40 47V72L24 84Z"
      />
    </svg>
  );
}

export function AdminBrand() {
  const { t } = useI18n();
  return (
    <div className="brand">
      <AdminBrandMark size={28} />
      <span className="brand-name">{t('app.name')}</span>
    </div>
  );
}
