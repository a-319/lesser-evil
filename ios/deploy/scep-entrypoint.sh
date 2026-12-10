#!/bin/sh
# Creates the SCEP certificate authority the first time, then serves SCEP. NanoMDM trusts
# devices whose identity certificates this CA issued.
set -e
cd /depot
if [ ! -f depot/ca.pem ]; then
  scepserver ca -init -years 20 -organization lesser.evil -common_name "lesser.evil device CA"
fi
exec scepserver -depot depot -port 8080 -challenge "$SCEP_CHALLENGE" -allowrenew 0
