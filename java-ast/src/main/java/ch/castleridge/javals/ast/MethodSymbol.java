/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.ast;


public final class MethodSymbol implements Symbol {

    private final String name;
    private final JType returnType;
    private final JType[] parameterTypes;
    private final TypeSymbol owner;
    private final SymbolKey key;
    private final boolean constructor;
    private final boolean synthetic;
    private final SymbolKey[] overriddenKeys;

    public MethodSymbol(String name,
                        JType returnType,
                        JType[] parameterTypes,
                        TypeSymbol owner,
                        SymbolKey key,
                        boolean constructor,
                        boolean synthetic,
                        SymbolKey[] overriddenKeys) {
        this.name = name == null ? "" : name;
        this.returnType = returnType == null ? JType.ERROR : returnType;
        this.parameterTypes = EmptyArrays.orEmpty(parameterTypes, EmptyArrays.JTYPE);
        this.owner = owner;
        this.key = key;
        this.constructor = constructor;
        this.synthetic = synthetic;
        this.overriddenKeys = EmptyArrays.orEmpty(overriddenKeys, EmptyArrays.SYMBOL_KEY);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public JType type() {
        return returnType;
    }

    public JType returnType() {
        return returnType;
    }

    public JType[] parameterTypes() {
        return parameterTypes;
    }

    public TypeSymbol owner() {
        return owner;
    }

    public boolean constructor() {
        return constructor;
    }

    @Override
    public SymbolKey key() {
        return key;
    }

    @Override
    public boolean synthetic() {
        return synthetic;
    }

    /**
     * Cross-file keys of methods this method overrides (superclass and
     * interface methods), empty when none or not computed.
     */
    public SymbolKey[] overriddenKeys() {
        return overriddenKeys;
    }
}
