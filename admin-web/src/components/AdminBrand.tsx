import { useI18n } from '../i18n';

export function AdminBrand() {
  const { t } = useI18n();
  return (
    <div className="brand">
      <svg viewBox="0 0 32 32" width="32" height="32" aria-hidden="true" focusable="false">
        <path fill="#75436D" d="M12,0 H20 A12,12 0,0 1,32,12 V20 A12,12 0,0 1,20,32 H3 A3,3 0,0 1,0,29 V12 A12,12 0,0 1,12,0 Z" />
        <path fill="#FFFCFF" transform="scale(0.2962963)" d="M24 20H36L64 60V20H80V84H66L40 47V72L24 84Z" />
      </svg>
      <span>{t('app.name')}</span>
    </div>
  );
}
