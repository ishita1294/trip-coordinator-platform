const link = uri => (/^https?:\/\//i.test(uri || '') ? uri : undefined);

export function attribution(items) {
  return items.map((item, index) => (
    <span key={index}>
      {index > 0 && ' · '}
      {link(item.uri) ? (
        <a href={link(item.uri)} target="_blank" rel="noreferrer">
          {item.name}
        </a>
      ) : (
        item.name
      )}
    </span>
  ));
}
