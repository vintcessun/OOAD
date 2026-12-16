#!/bin/bash
set -eu
mongosh --quiet --eval 'db.getSiblingDB("rbac_logs").createUser({user:"rbac",pwd:require("fs").readFileSync("/run/secrets/mongo-password","utf8").trim(),roles:[{role:"readWrite",db:"rbac_logs"}]})'
