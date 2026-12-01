#!/bin/sh
# Deletes the local Kubernetes cluster and everything in it, giving the memory back.
set -eu
kind delete cluster --name flash-seat
