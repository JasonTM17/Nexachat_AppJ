export type NavIconName =
  | 'overview'
  | 'users'
  | 'bots'
  | 'alerts'
  | 'feed'
  | 'reports'
  | 'moderation'
  | 'social'
  | 'encryption'
  | 'rules'
  | 'audit'
  | 'system'
  | 'security'
  | 'ops'
  | 'logout';

export function NavIcon({ name }: { name: NavIconName }) {
  return (
    <svg className="nav-ico" viewBox="0 0 24 24" aria-hidden="true">
      {iconPaths(name)}
    </svg>
  );
}

function iconPaths(name: NavIconName) {
  switch (name) {
    case 'overview':
      return (
        <>
          <rect x="3.5" y="3.5" width="7" height="7" rx="1.5" />
          <rect x="13.5" y="3.5" width="7" height="7" rx="1.5" />
          <rect x="3.5" y="13.5" width="7" height="7" rx="1.5" />
          <rect x="13.5" y="13.5" width="7" height="7" rx="1.5" />
        </>
      );
    case 'users':
      return (
        <>
          <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
          <circle cx="9" cy="7" r="3" />
          <path d="M22 21v-2a4 4 0 0 0-3-3.87" />
          <path d="M16 3.13a4 4 0 0 1 0 7.75" />
        </>
      );
    case 'bots':
      return (
        <>
          <rect x="4" y="8" width="16" height="11" rx="2.5" />
          <path d="M12 8V4.5" />
          <circle cx="12" cy="3" r="1" />
          <path d="M9 13h.01" />
          <path d="M15 13h.01" />
          <path d="M9.5 16.5h5" />
        </>
      );
    case 'alerts':
      return (
        <>
          <path d="M12 3.5 21 19.5H3Z" />
          <path d="M12 9.5v4.5" />
          <path d="M12 17h.01" />
        </>
      );
    case 'feed':
      return (
        <>
          <path d="M8 6h13" />
          <path d="M8 12h13" />
          <path d="M8 18h13" />
          <path d="M3 6h.01" />
          <path d="M3 12h.01" />
          <path d="M3 18h.01" />
        </>
      );
    case 'reports':
      return (
        <>
          <path d="M5 21V4" />
          <path d="M5 4h12l-2 4 2 4H5" />
        </>
      );
    case 'rules':
      return (
        <>
          <path d="M9 6h11" />
          <path d="M9 12h11" />
          <path d="M9 18h11" />
          <path d="M3.5 6.2 5.1 7.8 7.4 5" />
          <path d="M3.5 12.2 5.1 13.8 7.4 11" />
          <path d="M3.5 18.2 5.1 19.8 7.4 17" />
        </>
      );
    case 'moderation':
      return (
        <>
          <path d="M4 6h16" />
          <path d="M4 12h10" />
          <path d="M4 18h7" />
          <path d="m16 15 2 2 4-4" />
        </>
      );
    case 'social':
      return (
        <>
          <path d="M3 10.5v3a1.5 1.5 0 0 0 1.5 1.5H7l8 5V4l-8 5H4.5A1.5 1.5 0 0 0 3 10.5Z" />
          <path d="M18.5 8.5a4.5 4.5 0 0 1 0 7" />
        </>
      );
    case 'encryption':
      return (
        <>
          <rect x="5" y="11" width="14" height="9.5" rx="2" />
          <path d="M8 11V8a4 4 0 0 1 8 0v3" />
        </>
      );
    case 'audit':
      return (
        <>
          <circle cx="12" cy="12" r="8" />
          <path d="M12 8v5l3 2" />
        </>
      );
    case 'system':
      return <path d="M3 12h4l2.5-6 4 12L16 12h5" />;
    case 'security':
      return (
        <>
          <path d="M12 3 4.5 6v5.5c0 4.6 3.2 7.6 7.5 9.5 4.3-1.9 7.5-4.9 7.5-9.5V6Z" />
          <path d="m9 12 2 2 4-4" />
        </>
      );
    case 'ops':
      return (
        <>
          <rect x="3.5" y="4" width="17" height="6" rx="1.5" />
          <rect x="3.5" y="14" width="17" height="6" rx="1.5" />
          <path d="M7 7h.01" />
          <path d="M7 17h.01" />
        </>
      );
    case 'logout':
      return (
        <>
          <path d="M9 6H5.5A1.5 1.5 0 0 0 4 7.5v9A1.5 1.5 0 0 0 5.5 18H9" />
          <path d="M14 16.5 18.5 12 14 7.5" />
          <path d="M18 12H9" />
        </>
      );
  }
}
