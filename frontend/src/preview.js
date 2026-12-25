// Display strings preserve amounts. Only payment counts are used for analytics.
export const records = [
  ['Payment', 'PAY-10482', '28 Jun, 14:32', '−₹2,450.00', 'Success'],
  ['Transfer', 'TRF-20861', '28 Jun, 13:18', '−₹8,000.00', 'Completed'],
  ['Refund', 'REF-30912', '28 Jun, 11:05', '+₹1,200.00', 'Completed'],
  ['Credit', 'TXN-40931', '27 Jun, 17:20', '+₹15,000.00', 'Completed'],
  ['Payment', 'PAY-10481', '27 Jun, 16:24', '−₹960.00', 'Success'],
  ['Transfer', 'TRF-20860', '26 Jun, 15:11', '+₹2,100.00', 'Completed'],
  ['Payment', 'PAY-10480', '26 Jun, 12:40', '₹650.00', 'Failed'],
  ['Refund', 'REF-30911', '25 Jun, 10:20', '+₹790.00', 'Completed'],
  ['Payment', 'PAY-10479', '24 Jun, 09:00', '₹1,890.00', 'Pending'],
]

export const weeks = [
  { label: '22 – 28 Jun', counts: [110, 176, 148, 242, 189, 278, 141], previous: [80, 115, 102, 151, 124, 192, 113],
    start: 22, statuses: [1104, 82, 58, 40] },
  { label: '15 – 21 Jun', counts: [80, 115, 102, 151, 124, 192, 113], previous: [65, 99, 74, 104, 87, 150, 84],
    start: 15, statuses: [750, 60, 42, 25] },
]
