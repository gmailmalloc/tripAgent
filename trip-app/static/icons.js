const paths = {
  plus:'M5 12h14M12 5v14',
  panel:'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2M9 4v16',
  right:'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2m10 0v16',
  search:'M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0M16 16l5 5',
  help:'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M9 9a3 3 0 1 1 4.7 2.5q-1.7 1-1.7 3m0 3h.01',
  model:'M12 2 3 7v10l9 5 9-5V7L12 2M3 7l9 5 9-5M12 12v10M7.5 4.5l9 5',
  map:'m2 6 7-3 6 3 7-3v15l-7 3-6-3-7 3V6ZM9 3v15m6-12v15',
  bed:'M2 5v15m20 0v-8q0-3-3-3h-8v7M2 16h20m-13-5a2 2 0 1 1-4 0 2 2 0 1 1 4 0Z',
  ticket:'M3 5h18v4a3 3 0 0 0 0 6v4H3v-4a3 3 0 0 0 0-6Z M15 5v2m0 4v2m0 4v2',
  meal:'M3 3v5a4 4 0 0 0 8 0V3M7 3v18M20 3q-5 2-5 10h5m0-10v18',
  down:'m6 9 6 6 6-6',
  send:'M12 20V4m-7 7 7-7 7 7',
  pin:'M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0Zm-5 0a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  shield:'M12 2 4 5v6q0 7 8 11 8-4 8-11V5zM8.5 12l2.5 2.5 4.7-5',
  close:'m6 6 12 12M18 6 6 18',
  arrow:'M5 19 19 5M6 5h13v13',
  chat:'M9 20H5l-3 2 1-6a9 9 0 1 1 6 4Z',
  trash:'M3 6h18m-12 0V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7',
  date:'M5 5h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V7q0-2 2-2m2-3v6m10-6v6M3 11h18',
  wallet:'M20 10V8q0-2-2-2H5a2 2 0 0 1 0-4h12v4M3 4v14q0 2 2 2h13q2 0 2-2v-3M22 10h-6a2.5 2.5 0 0 0 0 5h6ZM17 12.5h.1',
  people:'M12 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M1 20q0-6 7-6t7 6m1-16a4 4 0 0 1 0 8m1 2q5 0 5 6',
  check:'m5 12 4.5 4.5L19 7',
  cloud:'M7 18a5 5 0 0 1-1.6-9.7A7 7 0 0 1 19 9a4.6 4.6 0 0 1 0 9M9 16l3 3 6-6'
};
export function icon(name, cls=''){
  return '<svg viewBox="0 0 24 24" aria-hidden="true" class="'+cls+'"><path d="'+paths[name]+'"/></svg>';
}
