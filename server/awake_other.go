//go:build !windows && !darwin

package main

const canKeepAwake = false

func keepAwake(bool) {}
